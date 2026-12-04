package cn.local.accountmanager.core;

import java.util.*;
import java.net.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Instant;
import static cn.local.accountmanager.core.LoginJson.*;

/** OAuth PKCE and the upstream CPA/sub2api file formats. */
public final class OAuthLogin {
    static final String OPENAI_CLIENT_ID="app_EMoamEEZ73f0CkXaXp7hrann";
    public enum Provider { OPENAI }
    public enum Method { AUTOFILL, MANUAL }
    public final Provider provider;
    public final Method method;
    public final String expectedEmail,expectedPhone,state,verifier;
    public final long deadline=System.currentTimeMillis()+900000;
    private boolean used;
    public OAuthLogin(Provider provider,String identifier) { this(provider,identifier,Method.MANUAL); }
    public OAuthLogin(Provider provider,String identifier,Method method) {
        this.provider=Objects.requireNonNull(provider);
        this.method=Objects.requireNonNull(method);
        String account=identifier==null?"":identifier;
        expectedPhone=normalizePhone(account);
        expectedEmail=expectedPhone.isEmpty()?account:"";
        state=random();verifier=random();
    }
    private static String random(){byte[] b=new byte[32];new SecureRandom().nextBytes(b);return Base64.getUrlEncoder().withoutPadding().encodeToString(b);}
    public int port(){return 1455;}
    public String redirect(){return "http://localhost:" + port() + "/auth/callback";}
    public String clientId(){return OPENAI_CLIENT_ID;}
    public String tokenEndpoint(){return "https://auth.openai.com/oauth/token";}
    public String authorizationUrl(){
        String challenge;try{challenge=Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));}catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
        Map<String,Object> p=object("client_id",clientId(),"response_type","code","redirect_uri",redirect(),"state",state,"code_challenge",challenge,"code_challenge_method","S256");
        p.put("scope","openid email profile offline_access");
        p.put("prompt","login");
        p.put("id_token_add_organizations","true");
        p.put("codex_cli_simplified_flow","true");
        if (!expectedEmail.isEmpty() && method==Method.AUTOFILL) p.put("login_hint",expectedEmail);
        return "https://auth.openai.com/oauth/authorize?" + form(p);
    }
    private Map<String,String> callbackParameters(String text){
        if(System.currentTimeMillis()>=deadline)throw new IllegalArgumentException("登录已超时，请重新开始。");
        URI uri;try{uri=new URI(text==null?"":text.trim());}catch(URISyntaxException e){throw new IllegalArgumentException("请粘贴完整 localhost 回调地址。");}
        if(text==null||text.length()>16384||!"http".equals(uri.getScheme())||!"localhost".equals(uri.getHost())||uri.getPort()!=port()||!URI.create(redirect()).getRawPath().equals(uri.getRawPath())||uri.getRawUserInfo()!=null||uri.getRawFragment()!=null)throw new IllegalArgumentException("请粘贴本次登录的完整 localhost 回调地址。");
        Map<String,String> p=query(uri.getRawQuery());
        if(!MessageDigest.isEqual(state.getBytes(StandardCharsets.US_ASCII),p.getOrDefault("state","").getBytes(StandardCharsets.UTF_8)))throw new IllegalArgumentException("回调不属于本次登录，请重新授权。");
        return p;
    }
    public boolean isDenial(String text){try{return callbackParameters(text).containsKey("error");}catch(IllegalArgumentException e){return false;}}
    public synchronized String validateCallback(String text){
        Map<String,String> p=callbackParameters(text);
        if(p.containsKey("error")){
            if("access_denied".equals(p.get("error")))throw new IllegalArgumentException("本次授权已被拒绝，请重新登录。");
            throw new IllegalArgumentException("官方网页未授予授权，请重新登录。");
        }
        String code=p.getOrDefault("code","");if(code.trim().isEmpty()||code.length()>8192)throw new IllegalArgumentException("回调缺少授权码。");
        if(used)throw new IllegalArgumentException("本次授权码已处理，请重新登录。");return code;
    }
    public synchronized Map<String,Object> takeExchange(String callback) {
        String code=validateCallback(callback);
        used=true;
        return object("grant_type","authorization_code","code",code,"redirect_uri",redirect(),
                "client_id",clientId(),"code_verifier",verifier);
    }
    public static Map<String,String> query(String query){Map<String,String> p=new LinkedHashMap<>();if(query==null)return p;for(String part:query.split("&")){if(part.isEmpty())continue;int at=part.indexOf('=');String k=unescape(at<0?part:part.substring(0,at));String v=unescape(at<0?"":part.substring(at+1));if(p.put(k,v)!=null)throw new IllegalArgumentException("回调包含重复参数。");}return p;}
    private static String escape(String s){try{return URLEncoder.encode(s,"UTF-8");}catch(UnsupportedEncodingException e){throw new IllegalStateException(e);}}
    private static String unescape(String s){try{return URLDecoder.decode(s,"UTF-8");}catch(UnsupportedEncodingException e){throw new IllegalStateException(e);}}
    public static String form(Map<String,Object> p){List<String> parts=new ArrayList<>();for(var entry:p.entrySet())parts.add(escape(entry.getKey())+"="+escape(entry.getValue().toString()));return String.join("&",parts);}
    static Map<String,Object> claims(String token){try{String[] p=token.split("\\.",-1);if(p.length!=3||p[1].length()>131072)return Collections.emptyMap();return map(decode(new String(Base64.getUrlDecoder().decode(p[1]),StandardCharsets.UTF_8)));}catch(IllegalArgumentException e){return Collections.emptyMap();}}
    public static String normalizePhone(String value) {
        if (value==null || value.length()>80) return "";
        int start=0,end=value.length();
        while(start<end&&phoneBoundarySpace(value.charAt(start)))start++;
        while(end>start&&phoneBoundarySpace(value.charAt(end-1)))end--;
        if(start==end||value.charAt(start)!='+') return "";
        StringBuilder digits=new StringBuilder(16).append('+');
        for(int i=start+1;i<end;i++){
            char c=value.charAt(i);
            if(c>='0'&&c<='9')digits.append(c);
            else if(c!=' '&&c!='-'&&c!='.'&&c!='('&&c!=')'&&c!='\u00A0'&&c!='\u202F')return "";
        }
        return digits.length()>=3&&digits.length()<=16&&digits.charAt(1)!='0'?digits.toString():"";
    }
    private static boolean phoneBoundarySpace(char value) {
        return Character.isSpaceChar(value)||value==0x85||(value>='\t'&&value<='\r');
    }
    static boolean verifiedPhoneClaim(String expected,Map<String,Object> tokenClaims) {
        Object number=tokenClaims.get("phone_number");
        if (number==null&&!tokenClaims.containsKey("phone_number")) return false;
        if (!(number instanceof String text)||!expected.equals(normalizePhone(text)))
            throw new IllegalArgumentException("官方授权返回的手机号与历史记录不一致。");
        Object verified=tokenClaims.get("phone_number_verified");
        if (verified!=null&&!Boolean.TRUE.equals(verified))
            throw new IllegalArgumentException("官方授权未确认该手机号已验证。");
        return Boolean.TRUE.equals(verified);
    }
    static String usableEmail(String value) {
        String email=value.trim();
        return email.length()<=254&&email.matches("[^\\s@]+@[^\\s@]+")
                &&email.chars().noneMatch(Character::isISOControl)?email:"";
    }
    public Credential parseTokens(String json,long now){
        Map<String,Object> p=map(decode(json));String access=string(p,"access_token"),refresh=string(p,"refresh_token"),id=string(p,"id_token");long seconds;
        try{seconds=Long.parseLong(String.valueOf(p.get("expires_in")));}catch(NumberFormatException e){throw new IllegalArgumentException("授权服务未返回有效期限。");}
        if(access.trim().isEmpty()||refresh.trim().isEmpty()||seconds<1||seconds>31536000)throw new IllegalArgumentException("授权服务未返回完整、可刷新的凭据。");
        Map<String,Object> c=claims(id),a=claims(access),idAuth=ManagedOpenAi.accountClaims(c),accessAuth=ManagedOpenAi.accountClaims(a);
        Map<String,Object> auth=idAuth.isEmpty()?accessAuth:idAuth;
        String email=string(c,"email"),account=string(auth,"chatgpt_account_id"),user=string(auth,"chatgpt_user_id"),plan=string(auth,"chatgpt_plan_type");
        if(email.isEmpty())email=string(map(a.get("https://api.openai.com/profile")),"email");
        if(email.isEmpty()&&!expectedPhone.isEmpty())email=string(a,"email");
        if(!expectedPhone.isEmpty()&&account.isEmpty())account=string(accessAuth,"chatgpt_account_id");
        if((email.isEmpty()&&expectedPhone.isEmpty())||account.isEmpty()||id.isEmpty())
            throw new IllegalArgumentException("授权结果缺少账号身份信息，未生成文件。");
        if(!expectedEmail.isEmpty()&&!expectedEmail.trim().equalsIgnoreCase(email.trim()))throw new IllegalArgumentException("登录账号与选择的历史账号不同，未保留此次凭据。请退出网页中的其他账号后重试。");
        long expiry=Math.addExact(now,seconds*1000);
        boolean unverifiedEmail=Boolean.FALSE.equals(c.get("email_verified"))||Boolean.FALSE.equals(a.get("email_verified"));
        if (!expectedPhone.isEmpty()) {
            if (!ManagedOpenAi.accountIdValue(account)) throw new IllegalArgumentException("官方授权未返回可核对的工作空间标识。");
            boolean idProof=verifiedPhoneClaim(expectedPhone,c);
            boolean accessProof=verifiedPhoneClaim(expectedPhone,a);
            if (!idProof&&!accessProof)
                throw new IllegalArgumentException("官方授权未返回可核对的已验证手机号。请在官方页面绑定邮箱后，使用该邮箱记录重新授权。");
            if (unverifiedEmail) email="";
            else if (!email.isEmpty()) {
                ManagedOpenAi.requireEmail(email,a);
                email=usableEmail(email);
            }
        } else {
            if (unverifiedEmail) throw new IllegalArgumentException("官方授权返回的邮箱尚未验证。");
            ManagedOpenAi.requireEmail(email,a);
        }
        ManagedOpenAi.requireSameIfKnown(account,string(idAuth,"chatgpt_account_id"));
        ManagedOpenAi.requireSameIfKnown(account,string(accessAuth,"chatgpt_account_id"));
        String accessUser=string(accessAuth,"chatgpt_user_id");
        if (user.isEmpty()) user=accessUser; else ManagedOpenAi.requireSameIfKnown(user,accessUser);
        long jwtExpiry=ManagedOpenAi.expiration(a);
        if (jwtExpiry>0) expiry=Math.min(expiry,jwtExpiry);
        if (expiry<=now) throw new IllegalArgumentException("授权结果已过期，请重新登录。");
        return new Credential(email,access,refresh,id,account,user,plan,now,expiry,expectedPhone);
    }
    public Credential exchange(String callback)throws IOException {
        byte[] body=form(takeExchange(callback)).getBytes(StandardCharsets.UTF_8);
        HttpURLConnection connection=(HttpURLConnection)new URL(tokenEndpoint()).openConnection();connection.setRequestMethod("POST");connection.setInstanceFollowRedirects(false);connection.setConnectTimeout(30000);connection.setReadTimeout(30000);connection.setDoOutput(true);connection.setRequestProperty("Accept","application/json");connection.setRequestProperty("Content-Type","application/x-www-form-urlencoded");connection.setFixedLengthStreamingMode(body.length);
        try{try(OutputStream output=connection.getOutputStream()){output.write(body);}int status=connection.getResponseCode();if(status!=200)throw new IOException("授权交换失败（HTTP "+status+"），请重新登录。");try(InputStream input=connection.getInputStream();ByteArrayOutputStream bytes=new ByteArrayOutputStream()){byte[] b=new byte[4096];int n;while((n=input.read(b))!=-1){if(bytes.size()+n>1048576)throw new IOException("授权响应过大。");bytes.write(b,0,n);}return parseTokens(bytes.toString(StandardCharsets.UTF_8.name()),System.currentTimeMillis());}}finally{Arrays.fill(body,(byte)0);connection.disconnect();}
    }
    public static boolean allowsFill(Provider provider,URI uri){
        return provider==Provider.OPENAI && uri!=null && "https".equals(uri.getScheme())
                && (uri.getPort()==-1||uri.getPort()==443) && uri.getRawUserInfo()==null
                && "auth.openai.com".equals(uri.getHost());
    }
    public static final class Credential {
        public final Provider provider=Provider.OPENAI;
        public final String email,access,refresh,idToken,accountId,userId,plan;
        public final String clientId=OPENAI_CLIENT_ID;
        public final long created,expires;
        public final String verifiedPhone;
        Credential(String email,String access,String refresh,String id,String account,String user,String plan,
                   long created,long expires,String verifiedPhone){
            this.email=email;this.access=access;this.refresh=refresh;idToken=id;accountId=account;userId=user;
            this.plan=plan;this.created=created;this.expires=expires;this.verifiedPhone=verifiedPhone;
        }
        public String displayIdentity() { return verifiedPhone.isEmpty()?email:verifiedPhone; }
        public boolean matchesIdentity(String identifier) {
            if (identifier==null||identifier.trim().isEmpty()) return false;
            if (!verifiedPhone.isEmpty()) return verifiedPhone.equals(normalizePhone(identifier));
            return !email.isEmpty()&&email.trim().equalsIgnoreCase(identifier.trim());
        }
        public boolean canExportAt(long now) {
            if(expires<=now || email.isEmpty()) return false;
            Map<String,Object> idClaims=claims(idToken);
            long idExpiry=ManagedOpenAi.expiration(idClaims);
            String idWorkspace=string(ManagedOpenAi.accountClaims(idClaims),"chatgpt_account_id");
            return accountId.equals(idWorkspace) && (idExpiry==0 || idExpiry>now);
        }
        private static String stamp(long ms){return Instant.ofEpochSecond(Math.floorDiv(ms,1000)).toString();}
        public String export(boolean sub2api){
            if(System.currentTimeMillis()>=expires)throw new IllegalArgumentException("登录令牌已到期，请重新登录后导出。");
            if(email.isEmpty())throw new IllegalArgumentException("官方授权未返回邮箱，当前不能生成 CPA 或 sub2api 文件。");
            if(!canExportAt(System.currentTimeMillis()))throw new IllegalArgumentException("当前工作空间需要重新授权才能导出文件。");
            Map<String,Object> p=object("access_token",access,"refresh_token",refresh);
            p.put("id_token",idToken);
            p.put("email",email);
            if (!sub2api) {
                p.put("type","codex");
                p.put("last_refresh",stamp(created));
                p.put("expired",stamp(expires));
                p.put("account_id",accountId);
                if(!plan.isEmpty())p.put("plan_type",plan);
                return encode(p);
            }
            p.put("client_id",clientId);
            p.put("expires_at",stamp(expires));
            p.put("chatgpt_account_id",accountId);
            if(!userId.isEmpty())p.put("chatgpt_user_id",userId);
            if(!plan.isEmpty())p.put("plan_type",plan);
            Map<String,Object> a=object("name",email,"platform","openai","type","oauth","credentials",p,
                    "extra",object("email",email),"concurrency",1,"priority",1,"rate_multiplier",1,"auto_pause_on_expired",true);
            return encode(object("type","sub2api-data","version",1,"exported_at",stamp(System.currentTimeMillis()),"proxies",Collections.emptyList(),"accounts",Collections.singletonList(a)));
        }
    }
}
