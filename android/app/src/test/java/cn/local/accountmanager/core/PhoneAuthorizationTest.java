package cn.local.accountmanager.core;

import org.junit.Test;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import static cn.local.accountmanager.core.LoginJson.*;
import static org.junit.Assert.*;

public class PhoneAuthorizationTest {
    private static final String PHONE = "+12025550123";
    private static final String FORMATTED = "+1 (202) 555-0123";
    private static final String OTHER_PHONE = "+12025550124";
    private static final long NOW = Instant.parse("2026-12-04T00:00:00Z").toEpochMilli();

    @Test public void openAiUrlsKeepVerifiedReturnWithoutExtraScopesOrLoginHints() {
        assertEquals(PHONE,OAuthLogin.normalizePhone("  +1 (202) 555.0123\u00A0"));
        assertEquals(PHONE,OAuthLogin.normalizePhone("+1\u202F202\u00A0555-0123"));
        for (String invalid : Arrays.asList(null,"12025550123","+02025550123","+1","+1234567890123456",
                "+１２０２５５５０１２３","+12025550123 ext 1","+1\n2025550123","tel:+12025550123")) {
            assertEquals("",OAuthLogin.normalizePhone(invalid));
        }
        var phone = new OAuthLogin(OAuthLogin.Provider.OPENAI,FORMATTED,OAuthLogin.Method.MANUAL);
        Map<String,String> params = OAuthLogin.query(URI.create(phone.authorizationUrl()).getRawQuery());
        assertEquals("openid email profile offline_access",params.get("scope"));
        assertFalse(params.containsKey("login_hint"));
        assertFalse(params.containsKey("connection"));
        var autofillEmail = new OAuthLogin(OAuthLogin.Provider.OPENAI,"alice@example.com",OAuthLogin.Method.AUTOFILL);
        var manualEmail = new OAuthLogin(OAuthLogin.Provider.OPENAI,"alice@example.com",OAuthLogin.Method.MANUAL);
        assertEquals("alice@example.com",OAuthLogin.query(URI.create(autofillEmail.authorizationUrl()).getRawQuery()).get("login_hint"));
        assertFalse(OAuthLogin.query(URI.create(manualEmail.authorizationUrl()).getRawQuery()).containsKey("login_hint"));
    }

    @Test public void phoneBindingRequiresPairedTopLevelTypedProofAndKeepsNoEmailOptional() {
        OAuthLogin login = new OAuthLogin(OAuthLogin.Provider.OPENAI,FORMATTED,OAuthLogin.Method.MANUAL);
        var grant=login.parseTokens(tokens(claims("acct-demo","user-demo",PHONE,true,""),
                claims("acct-demo","user-demo",null,null,"")),NOW);
        assertEquals(PHONE,grant.verifiedPhone);
        assertEquals(PHONE,grant.displayIdentity());
        assertEquals("",grant.email);
        assertTrue(grant.matchesIdentity(FORMATTED));
        assertFalse(grant.matchesIdentity(OTHER_PHONE));
        assertTrue(ManagedOpenAi.canPersist(grant));
        assertFalse(grant.canExportAt(NOW));
        assertThrows(IllegalArgumentException.class,()->grant.export(false));
        assertThrows(IllegalArgumentException.class,()->grant.export(true));

        var nested=claims("acct-demo","user-demo",null,null,"");
        map(nested.get("https://api.openai.com/auth")).put("phone_number",PHONE);
        map(nested.get("https://api.openai.com/auth")).put("phone_number_verified",true);
        assertThrows(IllegalArgumentException.class,()->login.parseTokens(tokens(nested,claims("acct-demo","user-demo",null,null,"")),NOW));
        for (Object flag : Arrays.asList(null,"true",false,1)) {
            var bad=claims("acct-demo","user-demo",PHONE,flag,"");
            assertThrows(IllegalArgumentException.class,()->login.parseTokens(tokens(bad,claims("acct-demo","user-demo",null,null,"")),NOW));
        }
        var good=claims("acct-demo","user-demo",PHONE,true,"");
        var conflict=claims("acct-demo","user-demo",OTHER_PHONE,true,"");
        assertThrows(IllegalArgumentException.class,()->login.parseTokens(tokens(good,conflict),NOW));
        var goodAccess = login.parseTokens(tokens(claims("acct-demo","user-demo",null,null,""),
                claims("acct-demo","user-demo",FORMATTED,true,"")),NOW);
        assertEquals(PHONE,goodAccess.verifiedPhone);
    }

    @Test public void officialManualLoginStillVerifiesSavedEmail() {
        var manual=new OAuthLogin(OAuthLogin.Provider.OPENAI,"alice@example.com",OAuthLogin.Method.MANUAL);
        URI url=URI.create(manual.authorizationUrl());
        assertEquals("auth.openai.com",url.getHost());
        assertFalse(OAuthLogin.query(url.getRawQuery()).containsKey("connection"));
        assertFalse(OAuthLogin.query(url.getRawQuery()).containsKey("login_hint"));
        assertEquals("alice@example.com",manual.parseTokens(OAuthLoginTest.tokens(manual.provider),NOW).displayIdentity());
        var wrong=new OAuthLogin(OAuthLogin.Provider.OPENAI,"other@example.com",OAuthLogin.Method.MANUAL);
        assertThrows(IllegalArgumentException.class,()->wrong.parseTokens(OAuthLoginTest.tokens(wrong.provider),NOW));
        var emailLogin=new OAuthLogin(OAuthLogin.Provider.OPENAI,"alice@example.com",OAuthLogin.Method.MANUAL);
        assertEquals("alice@example.com",emailLogin.parseTokens(tokens(claims("acct-demo","user-demo",PHONE,true,"alice@example.com"),
                claims("acct-demo","user-demo",PHONE,true,"")),NOW).displayIdentity());
        assertThrows(IllegalArgumentException.class,()->emailLogin.parseTokens(tokens(claims("acct-demo","user-demo",PHONE,true,""),
                claims("acct-demo","user-demo",PHONE,true,"")),NOW));
        var unverifiedEmail=claims("acct-demo","user-demo",null,null,"alice@example.com");
        unverifiedEmail.put("email_verified",false);
        assertThrows(IllegalArgumentException.class,()->emailLogin.parseTokens(tokens(unverifiedEmail,
                claims("acct-demo","user-demo",null,null,"")),NOW));
    }

    @Test public void protectedGrantRefreshPinsPreviousPhoneUserAndWorkspace() {
        OAuthLogin login=new OAuthLogin(OAuthLogin.Provider.OPENAI,PHONE,OAuthLogin.Method.MANUAL);
        var initial=login.parseTokens(tokens(claims("acct-demo","user-demo",PHONE,true,""),
                claims("acct-demo","user-demo",null,null,"")),NOW);
        Map<String,Object> saved=map(decode(encode(ManagedOpenAi.protectedStorageFields(initial))));
        var restored=ManagedOpenAi.restoreProtectedFields(saved,FORMATTED);
        assertEquals(PHONE,restored.verifiedPhone);
        assertThrows(IllegalArgumentException.class,()->ManagedOpenAi.restoreProtectedFields(saved,OTHER_PHONE));
        assertThrows(IllegalArgumentException.class,()->ManagedOpenAi.restoreProtectedFields(saved,"alice@example.com"));

        Map<String,Object> fresh=claims("acct-demo","user-demo",null,null,"");
        fresh.put("exp",NOW/1000+7200);
        var refreshed=ManagedOpenAi.parseRefreshed(restored,encode(object("access_token",jwt(fresh),
                "id_token",jwt(claims("acct-demo","user-demo",null,null,"")),"refresh_token","synthetic-rotated")),NOW);
        assertEquals(PHONE,refreshed.verifiedPhone);
        assertEquals("",refreshed.email);
        assertEquals("synthetic-rotated",refreshed.refresh);
        var again=ManagedOpenAi.restoreProtectedFields(map(decode(encode(ManagedOpenAi.protectedStorageFields(refreshed)))),PHONE);
        assertEquals(PHONE,again.verifiedPhone);
        for (var wrong : Arrays.asList(claims("other","user-demo",null,null,""),
                claims("acct-demo","other",null,null,""),claims("acct-demo","user-demo",OTHER_PHONE,true,""))) {
            wrong.put("exp",NOW/1000+7200);
            assertThrows(IllegalArgumentException.class,()->ManagedOpenAi.parseRefreshed(restored,
                    encode(object("access_token",jwt(wrong))),NOW));
        }
    }

    private static Map<String,Object> claims(String account,String user,String phone,Object verified,String email) {
        Map<String,Object> result=object("https://api.openai.com/auth",
                object("chatgpt_account_id",account,"chatgpt_user_id",user,"chatgpt_plan_type","plus"));
        if (phone!=null) result.put("phone_number",phone);
        if (verified!=null) result.put("phone_number_verified",verified);
        if (!email.isEmpty()) result.put("email",email);
        return result;
    }

    private static String tokens(Map<String,Object> id,Map<String,Object> access) {
        return encode(object("id_token",jwt(id),"access_token",jwt(access),"refresh_token","synthetic-refresh","expires_in",3600));
    }

    private static String jwt(Map<String,Object> claims) {
        return "header."+Base64.getUrlEncoder().withoutPadding().encodeToString(encode(claims).getBytes(StandardCharsets.UTF_8))+".synthetic";
    }
}
