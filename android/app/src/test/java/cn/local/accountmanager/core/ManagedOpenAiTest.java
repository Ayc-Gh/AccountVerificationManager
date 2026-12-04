package cn.local.accountmanager.core;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.Test;

import static cn.local.accountmanager.core.LoginJson.*;
import static org.junit.Assert.*;

public final class ManagedOpenAiTest {
    private static final long NOW=1_800_000_000_000L;
    private static final long EXPIRES=NOW/1000+3600;
    private static final String EMAIL="fixture@example.com", USER="fixture-user", START="workspace-start", TARGET="workspace-target";

    @Test public void refreshKeepsTheSelectedWorkspaceAndAcceptsRotatedCredentials() {
        OAuthLogin.Credential previous=signedIn();
        String access=jwt(START,USER,"plus",EXPIRES+60,EMAIL);
        OAuthLogin.Credential renewed=ManagedOpenAi.parseRefreshed(previous,encode(object("access_token",access)),NOW);
        assertEquals(START,renewed.accountId);
        assertEquals(USER,renewed.userId);
        assertEquals("plus",renewed.plan);
        assertSame(previous.refresh,renewed.refresh);
        assertSame(previous.idToken,renewed.idToken);
        assertEquals((EXPIRES+60)*1000,renewed.expires);
        OAuthLogin.Credential rotated=ManagedOpenAi.parseRefreshed(renewed,encode(object("refresh_token","rotated")),NOW);
        assertEquals("rotated",rotated.refresh);
        assertEquals(renewed.expires,rotated.expires);
    }

    @Test public void previouslySavedCurrentWorkspaceSurvivesRemovalOfThePicker() {
        OAuthLogin.Credential previous=signedIn();
        String currentAccess=jwt(TARGET,USER,"self_serve_business_prolite",EXPIRES+60,EMAIL);
        var stored=ManagedOpenAi.protectedStorageFields(previous);
        stored.put("account",TARGET);
        stored.put("access",currentAccess);
        stored.put("plan","self_serve_business_prolite");
        OAuthLogin.Credential restored=ManagedOpenAi.restoreProtectedFields(
                map(decode(encode(stored))),EMAIL.toUpperCase(java.util.Locale.ROOT));
        assertEquals(TARGET,restored.accountId);
        assertEquals(currentAccess,restored.access);
        assertEquals("self_serve_business_prolite",restored.plan);
        assertEquals(previous.idToken,restored.idToken);
        assertFalse(restored.canExportAt(NOW));
        assertThrows(IllegalArgumentException.class,
                ()->ManagedOpenAi.parseRefreshed(restored,encode(object("access_token",jwt(START,USER,"plus",EXPIRES,EMAIL))),NOW));
        String newId=jwt(TARGET,USER,"self_serve_business_prolite",EXPIRES+120,EMAIL);
        OAuthLogin.Credential ready=ManagedOpenAi.parseRefreshed(restored,encode(object("id_token",newId)),NOW);
        assertEquals(TARGET,ready.accountId);
        assertTrue(ready.canExportAt(NOW));
    }

    @Test public void refreshedTokensRejectWrongIdentityAndExpiredAccess() {
        OAuthLogin.Credential previous=signedIn();
        for (String invalid:new String[]{jwt(TARGET,USER,"free",EXPIRES,EMAIL),jwt(START,"wrong-user","plus",EXPIRES,EMAIL),
                jwt(START,USER,"plus",EXPIRES,"different@example.com"),jwt(START,USER,"plus",NOW/1000-1,EMAIL)}) {
            assertThrows(IllegalArgumentException.class,
                    ()->ManagedOpenAi.parseRefreshed(previous,encode(object("access_token",invalid)),NOW));
        }
        assertThrows(IllegalArgumentException.class,
                ()->ManagedOpenAi.parseRefreshed(previous,encode(object("id_token",jwt(START,"wrong-user","",EXPIRES,EMAIL))),NOW));
    }

    private static OAuthLogin.Credential signedIn() {
        return new OAuthLogin(OAuthLogin.Provider.OPENAI,EMAIL).parseTokens(encode(object(
                "access_token",jwt(START,USER,"free",EXPIRES,EMAIL),"refresh_token","synthetic-refresh",
                "id_token",jwt(START,USER,"free",EXPIRES+5,EMAIL),"expires_in",3600)),NOW);
    }

    private static String jwt(String workspace,String user,String plan,long expiry,String email) {
        String json=encode(object("exp",expiry,"email",email,"https://api.openai.com/profile",object("email",email),
                "https://api.openai.com/auth",object("chatgpt_account_id",workspace,"chatgpt_user_id",user,"chatgpt_plan_type",plan)));
        return "header."+Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8))+".synthetic";
    }
}
