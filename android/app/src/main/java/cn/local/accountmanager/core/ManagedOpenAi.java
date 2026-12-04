package cn.local.accountmanager.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import javax.net.ssl.HttpsURLConnection;
import static cn.local.accountmanager.core.LoginJson.*;

/** The fixed OpenAI endpoints which maintain a single verified OAuth grant. */
public final class ManagedOpenAi {
    private static final String TOKEN_URL="https://auth.openai.com/oauth/token";
    private static final long MAX_EXPIRY=253402300799999L, MAX_TOKEN_LIFETIME=31536000000L;

    public static final class AuthorizationExpired extends IOException {
        public AuthorizationExpired() { super("保存的授权已失效，请重新登录。"); }
    }
    private record Reply(int status,String body) {}

    private ManagedOpenAi() {}

    public static boolean canPersist(OAuthLogin.Credential credential) {
        if (credential==null || credential.userId.trim().isEmpty() || !accountIdValue(credential.accountId)) return false;
        if (credential.verifiedPhone.isEmpty()) return !credential.email.isEmpty();
        if (!credential.verifiedPhone.equals(OAuthLogin.normalizePhone(credential.verifiedPhone))) return false;
        return hasExactOwner(credential.accountId,credential.userId,accountClaims(OAuthLogin.claims(credential.access)))
                || hasExactOwner(credential.accountId,credential.userId,accountClaims(OAuthLogin.claims(credential.idToken)));
    }

    static boolean accountIdValue(String value) {
        return value!=null && value.matches("[a-zA-Z0-9_-]{1,128}");
    }

    static Map<String,Object> accountClaims(Map<String,Object> jwt) {
        return map(jwt.get("https://api.openai.com/auth"));
    }

    static long expiration(Map<String,Object> jwt) {
        return jwt.get("exp") instanceof Long seconds && seconds>0 && seconds<=MAX_EXPIRY/1000 ? seconds*1000L : 0;
    }

    static void requireSameIfKnown(String expected,String actual) {
        if (!actual.isEmpty() && !expected.equals(actual)) throw new IllegalArgumentException("授权返回的账号或工作空间不匹配。");
    }

    private static void requireManaged(OAuthLogin.Credential credential) {
        if (!canPersist(credential)) throw new IllegalArgumentException("此登录缺少可验证的 ChatGPT 用户身份。请重新授权。");
    }

    public static OAuthLogin.Credential refresh(OAuthLogin.Credential previous,AccountDashboard.Request request) throws IOException {
        requireManaged(previous);
        Reply reply=postRefresh(object("grant_type","refresh_token","client_id",previous.clientId,
                "refresh_token",previous.refresh),request);
        if (reply.status()!=200) {
            if (reply.status()==401 || isRevoked(reply)) throw new AuthorizationExpired();
            throw new IOException("暂时无法更新登录，请重试。");
        }
        return parseRefreshed(previous,reply.body(),System.currentTimeMillis());
    }

    private static boolean isRevoked(Reply reply) {
        if (reply.status()!=400) return false;
        try {
            Map<String,Object> fields=map(decode(reply.body()));
            String code=string(fields,"error");
            if (code.isEmpty()) code=string(map(fields.get("error")),"code");
            return switch (code) {
                case "invalid_grant", "refresh_token_reused", "refresh_token_expired", "refresh_token_invalidated" -> true;
                default -> false;
            };
        } catch (IllegalArgumentException ignored) { return false; }
    }

    private static String replacement(Map<String,Object> fields,String key,String previous) {
        if (fields.get(key)==null) return previous;
        String replacement=string(fields,key);
        if (replacement.trim().isEmpty()) throw new IllegalArgumentException("刷新返回无效凭据。");
        return replacement;
    }

    static OAuthLogin.Credential parseRefreshed(OAuthLogin.Credential previous,String json,long now) {
        requireManaged(previous);
        Map<String,Object> fields=map(decode(json));
        if (fields.get("access_token")==null && fields.get("refresh_token")==null && fields.get("id_token")==null)
            throw new IllegalArgumentException("刷新没有返回凭据。");
        String access=replacement(fields,"access_token",previous.access);
        String refresh=replacement(fields,"refresh_token",previous.refresh);
        String id=replacement(fields,"id_token",previous.idToken);
        long expires=previous.expires;
        String plan=previous.plan;
        String email=previous.email;
        boolean phoneBound=!previous.verifiedPhone.isEmpty();
        if (!access.equals(previous.access)) {
            Map<String,Object> jwt=OAuthLogin.claims(access), identity=accountClaims(jwt);
            verifyIdentity(previous,identity);
            if (phoneBound) email=refreshPhoneEmail(previous.verifiedPhone,email,jwt);
            else requireEmail(email,jwt);
            expires=checkExpiry(jwt,now);
            plan=string(identity,"chatgpt_plan_type");
        }
        if (!id.equals(previous.idToken)) {
            Map<String,Object> claims=OAuthLogin.claims(id), identity=accountClaims(claims);
            if (!previous.userId.equals(string(identity,"chatgpt_user_id")))
                throw new IllegalArgumentException("刷新返回的用户身份不匹配。");
            if (phoneBound) {
                requireSameIfKnown(previous.accountId,string(identity,"chatgpt_account_id"));
                email=refreshPhoneEmail(previous.verifiedPhone,email,claims);
            } else if (!sameEmail(email,string(claims,"email"))) {
                throw new IllegalArgumentException("刷新返回的用户身份不匹配。");
            }
            if (plan.isEmpty() && previous.accountId.equals(string(identity,"chatgpt_account_id")))
                plan=string(identity,"chatgpt_plan_type");
        }
        return credential(email,access,refresh,id,previous.accountId,previous.userId,plan,now,expires,previous.verifiedPhone);
    }

    private static String refreshPhoneEmail(String verifiedPhone,String previousEmail,Map<String,Object> jwt) {
        // Refresh is pinned to the existing account/user. Omitted phone claims do not replace the
        // earlier verified binding, but an explicit contradiction invalidates the refresh.
        OAuthLogin.verifiedPhoneClaim(verifiedPhone,jwt);
        String email=string(jwt,"email");
        if (email.isEmpty()) email=string(map(jwt.get("https://api.openai.com/profile")),"email");
        requireEmail(previousEmail.isEmpty()?email:previousEmail,jwt);
        if (Boolean.FALSE.equals(jwt.get("email_verified"))) return previousEmail;
        return previousEmail.isEmpty()?OAuthLogin.usableEmail(email):previousEmail;
    }

    private static long checkExpiry(Map<String,Object> jwt,long now) {
        long expires=expiration(jwt);
        if (expires<=now || expires-now>MAX_TOKEN_LIFETIME) throw new IllegalArgumentException("官方访问期限无效。");
        return expires;
    }

    private static void verifyIdentity(OAuthLogin.Credential previous,Map<String,Object> identity) {
        if (!previous.accountId.equals(string(identity,"chatgpt_account_id"))
                || !previous.userId.equals(string(identity,"chatgpt_user_id")))
            throw new IllegalArgumentException("官方服务返回的用户或工作空间不匹配。");
    }

    private static boolean sameEmail(String expected,String returned) {
        return returned.isEmpty() || expected.trim().equalsIgnoreCase(returned.trim());
    }

    static void requireEmail(String expected,Map<String,Object> jwt) {
        if (!sameEmail(expected,string(jwt,"email"))
                || !sameEmail(expected,string(map(jwt.get("https://api.openai.com/profile")),"email")))
            throw new IllegalArgumentException("官方服务返回的用户邮箱不匹配。");
    }

    public static Map<String,Object> protectedStorageFields(OAuthLogin.Credential credential) {
        requireManaged(credential);
        Map<String,Object> fields=object("email",credential.email,"access",credential.access,"refresh",credential.refresh,"id",credential.idToken,
                "account",credential.accountId,"user",credential.userId,"plan",credential.plan,"created",credential.created,"expires",credential.expires);
        if (!credential.verifiedPhone.isEmpty()) fields.put("verified_phone",credential.verifiedPhone);
        return fields;
    }

    public static OAuthLogin.Credential restoreProtectedFields(Map<String,Object> fields,String expectedAccount) {
        String email=string(fields,"email"), access=string(fields,"access"), refresh=string(fields,"refresh"), id=string(fields,"id");
        String account=string(fields,"account"), user=string(fields,"user");
        String phone=string(fields,"verified_phone"), expectedPhone=OAuthLogin.normalizePhone(expectedAccount);
        long created=fields.get("created") instanceof Long value?value:0;
        long expires=fields.get("expires") instanceof Long value?value:0;
        boolean matched=expectedPhone.isEmpty()
                ? phone.isEmpty()&&!email.isEmpty()&&expectedAccount!=null&&!expectedAccount.trim().isEmpty()&&sameEmail(expectedAccount,email)
                : expectedPhone.equals(phone)&&(email.isEmpty()||email.equals(OAuthLogin.usableEmail(email)));
        if (!matched || access.isEmpty() || refresh.isEmpty() || id.isEmpty()
                || !accountIdValue(account) || user.isEmpty() || created<=0 || expires<=0 || expires>MAX_EXPIRY)
            throw new IllegalArgumentException("保存的授权数据无效。");
        Map<String,Object> accessJwt=OAuthLogin.claims(access), idJwt=OAuthLogin.claims(id);
        Map<String,Object> accessIdentity=accountClaims(accessJwt), idIdentity=accountClaims(idJwt);
        requireSameIfKnown(user,string(idIdentity,"chatgpt_user_id"));
        requireSameIfKnown(account,string(accessIdentity,"chatgpt_account_id"));
        requireSameIfKnown(user,string(accessIdentity,"chatgpt_user_id"));
        if (!account.equals(string(idIdentity,"chatgpt_account_id")) && !account.equals(string(accessIdentity,"chatgpt_account_id")))
            throw new IllegalArgumentException("保存的工作空间身份无效。");
        if (!phone.isEmpty()) {
            requireSameIfKnown(account,string(idIdentity,"chatgpt_account_id"));
            if (!hasExactOwner(account,user,accessIdentity)&&!hasExactOwner(account,user,idIdentity))
                throw new IllegalArgumentException("保存的手机号授权缺少可核对的用户身份。");
            OAuthLogin.verifiedPhoneClaim(phone,accessJwt);
            OAuthLogin.verifiedPhoneClaim(phone,idJwt);
        }
        return credential(email,access,refresh,id,account,user,string(fields,"plan"),created,expires,phone);
    }

    private static boolean hasExactOwner(String account,String user,Map<String,Object> claims) {
        return account.equals(string(claims,"chatgpt_account_id"))&&user.equals(string(claims,"chatgpt_user_id"));
    }

    private static OAuthLogin.Credential credential(String email,String access,String refresh,String id,String account,String user,
                                                      String plan,long created,long expires,String verifiedPhone) {
        return new OAuthLogin.Credential(email,access,refresh,id,account,user,plan,created,expires,verifiedPhone);
    }

    private static Reply postRefresh(Map<String,Object> fields,AccountDashboard.Request request) throws IOException {
        request.verify();
        byte[] bytes=encode(fields).getBytes(StandardCharsets.UTF_8);
        HttpsURLConnection connection=(HttpsURLConnection)URI.create(TOKEN_URL).toURL().openConnection();
        try {
            connection.setRequestMethod("POST");
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(10000);
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(bytes.length);
            connection.setRequestProperty("Accept","application/json");
            connection.setRequestProperty("Content-Type","application/json");
            connection.setRequestProperty("Cache-Control","no-store");
            request.attach(connection);
            request.verify();
            try (OutputStream output=connection.getOutputStream()) {
                request.verify();
                output.write(bytes);
            }
            int status=connection.getResponseCode();
            try (InputStream input=status==200?connection.getInputStream():connection.getErrorStream();
                 ByteArrayOutputStream response=new ByteArrayOutputStream()) {
                if (input==null) return new Reply(status,"");
                byte[] buffer=new byte[4096];
                long started=System.nanoTime();
                int count;
                while ((count=input.read(buffer))!=-1) {
                    request.verify();
                    if (count>1048576-response.size() || System.nanoTime()-started>10000000000L)
                        throw new IOException("官方授权响应过大或超时。");
                    response.write(buffer,0,count);
                }
                request.verify();
                return new Reply(status,response.toString(StandardCharsets.UTF_8.name()));
            }
        } finally {
            Arrays.fill(bytes,(byte)0);
            request.detach(connection);
            connection.disconnect();
        }
    }
}
