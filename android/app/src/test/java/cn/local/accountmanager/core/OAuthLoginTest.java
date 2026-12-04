package cn.local.accountmanager.core;

import org.junit.Test;
import static org.junit.Assert.*;
import static cn.local.accountmanager.core.LoginJson.*;
import java.util.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;

public final class OAuthLoginTest {
    public static String tokens(OAuthLogin.Provider provider){
        assertEquals(OAuthLogin.Provider.OPENAI,provider);
        String id="header."+Base64.getUrlEncoder().withoutPadding().encodeToString(encode(object("email","alice@example.com","https://api.openai.com/auth",object("chatgpt_account_id","acct-demo","chatgpt_user_id","user-demo","chatgpt_plan_type","plus"))).getBytes(StandardCharsets.UTF_8))+".synthetic";
        return encode(object("access_token","synthetic-access","refresh_token","synthetic-refresh","id_token",id,"expires_in",3600));
    }
    private void reject(Runnable action){assertThrows(IllegalArgumentException.class,action::run);}
    @Test public void pkceRandomnessAndHash()throws Exception{
        for(var provider:OAuthLogin.Provider.values()){
            OAuthLogin f=new OAuthLogin(provider,"alice@example.com"),other=new OAuthLogin(provider,"");assertEquals(43,f.verifier.length());assertEquals(43,f.state.length());assertNotEquals(f.state,other.state);assertNotEquals(f.verifier,other.verifier);
            URI uri=URI.create(f.authorizationUrl());assertEquals("https",uri.getScheme());Map<String,String> q=OAuthLogin.query(uri.getRawQuery());assertEquals(f.redirect(),q.get("redirect_uri"));assertEquals("S256",q.get("code_challenge_method"));assertEquals(f.state,q.get("state"));assertEquals(Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(f.verifier.getBytes(StandardCharsets.US_ASCII))),q.get("code_challenge"));assertFalse(f.authorizationUrl().contains(f.verifier));
        }
    }
    @Test public void exactOpenAiEndpoints(){
        OAuthLogin flow=new OAuthLogin(OAuthLogin.Provider.OPENAI,"");
        URI authorization=URI.create(flow.authorizationUrl());
        assertEquals("https",authorization.getScheme());
        assertEquals("auth.openai.com",authorization.getRawAuthority());
        assertEquals("/oauth/authorize",authorization.getRawPath());
        assertEquals("https://auth.openai.com/oauth/token",flow.tokenEndpoint());
        assertEquals("http://localhost:1455/auth/callback",flow.redirect());
    }
    @Test public void defaultManualUrlDoesNotHintTheSavedEmail(){
        for(var provider:OAuthLogin.Provider.values()){
            OAuthLogin flow=new OAuthLogin(provider,"alice@example.com");
            Map<String,String> query=OAuthLogin.query(URI.create(flow.authorizationUrl()).getRawQuery());
            assertEquals(OAuthLogin.Method.MANUAL,flow.method);
            assertFalse(query.containsKey("login_hint"));
            assertEquals("alice@example.com",flow.expectedEmail);
        }
    }
    @Test public void callbackAndOneTimeExchange(){
        OAuthLogin flow=new OAuthLogin(OAuthLogin.Provider.OPENAI,"");
        String url=flow.redirect()+"?code=demo%2Bcode&state="+flow.state;
        assertEquals("demo+code",flow.validateCallback(url));
        assertEquals(object("grant_type","authorization_code","code","demo+code","redirect_uri",flow.redirect(),
                "client_id",flow.clientId(),"code_verifier",flow.verifier),flow.takeExchange(url));
        reject(()->flow.takeExchange(url));
    }
    @Test public void callbackOriginStatePathAndDuplicateRejection(){for(var p:OAuthLogin.Provider.values()){OAuthLogin f=new OAuthLogin(p,"");String u=f.redirect()+"?code=demo&state="+f.state;for(String bad:new String[]{u.replace("http:","https:"),u.replace("localhost","localhost.evil.invalid"),u.replace("localhost","127.0.0.1"),u.replace("localhost","user@localhost"),u.replace(":"+f.port(),":8888"),u.replace(URI.create(f.redirect()).getPath(),"/other"),u+"#fragment",u+"&state="+f.state,u+"&code=other",u.replace(f.state,"other"),f.redirect()+"?state="+f.state,"demo","",null})reject(()->f.validateCallback(bad));}}
    @Test public void callbackDenial(){OAuthLogin f=new OAuthLogin(OAuthLogin.Provider.OPENAI,"");reject(()->f.validateCallback(f.redirect()+"?error=access_denied&state="+f.state));assertTrue(f.isDenial(f.redirect()+"?error=access_denied&state="+f.state));assertFalse(f.isDenial(f.redirect()+"?error=access_denied&state=other"));}
    @Test public void openaiIdentity(){OAuthLogin f=new OAuthLogin(OAuthLogin.Provider.OPENAI,"ALICE@EXAMPLE.COM");var c=f.parseTokens(tokens(f.provider),System.currentTimeMillis());assertEquals("alice@example.com",c.email);assertEquals("acct-demo",c.accountId);assertEquals("user-demo",c.userId);assertEquals("plus",c.plan);assertEquals(3600000,c.expires-c.created);}
    @Test public void wrongAccountRejected(){for(var p:OAuthLogin.Provider.values()){OAuthLogin f=new OAuthLogin(p,"bob@example.com");reject(()->f.parseTokens(tokens(p),System.currentTimeMillis()));}}
    @Test public void refreshTokenRequired(){for(var p:OAuthLogin.Provider.values()){OAuthLogin f=new OAuthLogin(p,"");Map<String,Object> t=map(decode(tokens(p)));t.remove("refresh_token");reject(()->f.parseTokens(encode(t),System.currentTimeMillis()));}}
    @Test public void tokenExpiryMustBeBoundedInteger(){for(var p:OAuthLogin.Provider.values()){OAuthLogin f=new OAuthLogin(p,"");for(Object expiry:Arrays.asList(0,-1,31536001,1.5,"bad")){Map<String,Object> t=map(decode(tokens(p)));t.put("expires_in",expiry);reject(()->f.parseTokens(encode(t),System.currentTimeMillis()));}}}
    @Test public void incompleteAndInvalidTokens(){OAuthLogin f=new OAuthLogin(OAuthLogin.Provider.OPENAI,"");for(String json:new String[]{"{}","[]","null","{","\"string\""})reject(()->f.parseTokens(json,System.currentTimeMillis()));Map<String,Object> t=map(decode(tokens(f.provider)));t.put("id_token","header.e30.signature");reject(()->f.parseTokens(encode(t),System.currentTimeMillis()));}
    @Test public void cpaCodexTokenStorage(){
        OAuthLogin flow=new OAuthLogin(OAuthLogin.Provider.OPENAI,"");
        var credential=flow.parseTokens(tokens(flow.provider),System.currentTimeMillis());
        Map<String,Object> out=map(decode(credential.export(false)));
        assertEquals("codex",out.get("type"));
        assertEquals(credential.access,out.get("access_token"));
        assertEquals(credential.refresh,out.get("refresh_token"));
        assertEquals(credential.idToken,out.get("id_token"));
        assertEquals(credential.email,out.get("email"));
        assertEquals(credential.accountId,out.get("account_id"));
        assertEquals(credential.plan,out.get("plan_type"));
        assertEquals(credential.created/1000,Instant.parse(string(out,"last_refresh")).getEpochSecond());
        assertEquals(credential.expires/1000,Instant.parse(string(out,"expired")).getEpochSecond());
    }
    @Test public void sub2apiOpenAiNativeDataBundle(){
        OAuthLogin flow=new OAuthLogin(OAuthLogin.Provider.OPENAI,"");
        var credential=flow.parseTokens(tokens(flow.provider),System.currentTimeMillis());
        Map<String,Object> out=map(decode(credential.export(true)));
        assertEquals("sub2api-data",out.get("type"));
        assertEquals(1L,out.get("version"));
        assertEquals(Collections.emptyList(),out.get("proxies"));
        List<?> accounts=(List<?>)out.get("accounts");
        assertEquals(1,accounts.size());
        Map<String,Object> account=map(accounts.get(0));
        assertEquals("openai",account.get("platform"));
        assertEquals("oauth",account.get("type"));
        assertEquals(1L,account.get("concurrency"));
        Map<String,Object> credentials=map(account.get("credentials"));
        assertEquals(credential.access,credentials.get("access_token"));
        assertEquals(credential.refresh,credentials.get("refresh_token"));
        assertEquals(credential.idToken,credentials.get("id_token"));
        assertEquals(credential.email,credentials.get("email"));
        assertEquals(credential.clientId,credentials.get("client_id"));
        assertEquals(credential.accountId,credentials.get("chatgpt_account_id"));
        assertEquals(credential.userId,credentials.get("chatgpt_user_id"));
        assertEquals(credential.plan,credentials.get("plan_type"));
        assertEquals(credential.expires/1000,Instant.parse(string(credentials,"expires_at")).getEpochSecond());
        assertEquals(object("email",credential.email),account.get("extra"));
    }
    @Test public void exportsExcludeHistoryAndLoginSecrets(){for(var p:OAuthLogin.Provider.values()){OAuthLogin f=new OAuthLogin(p,"");var c=f.parseTokens(tokens(p),System.currentTimeMillis());String output=c.export(false)+c.export(true);assertFalse(output.contains("password"));assertFalse(output.contains("otpauth"));assertFalse(output.contains("code_verifier"));assertFalse(output.contains(f.state));assertFalse(output.contains(f.verifier));}}
    @Test public void expiredCredentialsNeverExport(){for(var p:OAuthLogin.Provider.values()){OAuthLogin f=new OAuthLogin(p,"");var c=f.parseTokens(tokens(p),System.currentTimeMillis()-86400000);reject(()->c.export(false));reject(()->c.export(true));}}
    @Test public void exactOpenAiHttpsOriginOnly(){
        OAuthLogin.Provider provider=OAuthLogin.Provider.OPENAI;
        assertTrue(OAuthLogin.allowsFill(provider,URI.create("https://auth.openai.com/login")));
        assertTrue(OAuthLogin.allowsFill(provider,URI.create("https://auth.openai.com:443/login")));
        for(String url:new String[]{"http://auth.openai.com","https://auth.openai.com.evil.invalid","https://user@auth.openai.com",
                "https://auth.openai.com:8443","https://accounts.google.com","https://example.com","file:///login"})
            assertFalse(OAuthLogin.allowsFill(provider,URI.create(url)));
    }
    @Test public void jsonEscapesUnicodeAndControls(){Map<String,Object> v=object("中文😀","引号\"换行\n反斜线\\\t","array",Arrays.asList(true,false,null,1L));assertEquals(v,decode(encode(v)));}
    @Test public void jsonRejectsDuplicateAndMalformed(){for(String s:new String[]{"{\"a\":1,\"a\":2}","{\"a\":1,}","[1,]","01","NaN","\"\\q\"","true false","{","\"raw\nline\""})reject(()->decode(s));}
}
