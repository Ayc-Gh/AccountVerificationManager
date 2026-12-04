package cn.local.accountmanager.core;

import org.junit.Test;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.Assert.*;
import static cn.local.accountmanager.core.LoginJson.*;

public final class AccountDashboardTest {
    private static final long NOW = Instant.parse("2026-12-03T00:00:00Z").toEpochMilli();
    private static final String USAGE = "/wham/usage";
    private static final String CARDS = "/wham/rate-limit-reset-credits";
    private static final String SUBSCRIPTION = "/subscriptions?account_id=acct-demo";
    private static final String WORKSPACES = "/accounts/check/v4-2023-04-27";
    private static final String MEMBERSHIPS = "/wham/accounts/check";
    private static final String OWN_MEMBER = "/accounts/acct-demo/users?offset=0&limit=4&query=alice%40example.com";

    private OAuthLogin.Credential credential() {
        OAuthLogin login = new OAuthLogin(OAuthLogin.Provider.OPENAI,"alice@example.com");
        return login.parseTokens(OAuthLoginTest.tokens(login.provider),NOW);
    }

    private AccountDashboard.Snapshot fetch(String usage,String cards,String subscription) {
        return fetch(usage,cards,subscription,"{}");
    }

    private AccountDashboard.Snapshot fetch(String usage,String cards,String subscription,String workspaces) {
        return fetch(usage,cards,subscription,workspaces,"{}");
    }

    private AccountDashboard.Snapshot fetch(String usage,String cards,String subscription,String workspaces,String memberships) {
        return fetch(usage,cards,subscription,workspaces,memberships,"{}");
    }

    private AccountDashboard.Snapshot fetch(String usage,String cards,String subscription,String workspaces,String memberships,
                                            String ownMember) {
        return AccountDashboard.read(credential(),new AccountDashboard.Request(()->true),()->NOW,(path,body,credential,request)->{
            assertNull(body);
            return switch (path) {
                case USAGE -> usage;
                case CARDS -> cards;
                case SUBSCRIPTION -> subscription;
                case WORKSPACES -> workspaces;
                case MEMBERSHIPS -> memberships;
                case OWN_MEMBER -> ownMember;
                default -> throw new AssertionError(path);
            };
        });
    }

    @Test public void reportsExactWindowsAndCalendarSubscriptionDate() {
        String usage = encode(object("account_id","acct-demo","user_id","user-demo","email","ALICE@example.com","plan_type","business",
                "rate_limit",object(
                        "primary_window",object("limit_window_seconds",604800,"used_percent",62.5,"reset_at",1800123456L),
                        "secondary_window",object("limit_window_seconds",18000,"used_percent",3,"reset_at",1800000000L))));
        String subscription = encode(object("plan_type","Business Premium","active_start","2026-12-01T20:00:00+08:00",
                "active_until","2026-12-31T20:00:00+08:00","expires_in",30));
        var snapshot = fetch(usage,"{\"available_count\":2}",subscription);
        assertEquals("business",snapshot.plan());
        assertFalse(snapshot.planFromAuthorization());
        assertEquals(Long.valueOf(Instant.parse("2026-12-01T12:00:00Z").toEpochMilli()),snapshot.subscriptionStartsAt());
        assertEquals(Long.valueOf(Instant.parse("2026-12-31T12:00:00Z").toEpochMilli()),snapshot.subscriptionExpiresAt());
        assertEquals(97.0,snapshot.fiveHours().remainingPercent(),0.0);
        assertEquals(Long.valueOf(1800000000000L),snapshot.fiveHours().resetAt());
        assertEquals(37.5,snapshot.sevenDays().remainingPercent(),0.0);
        assertEquals(Long.valueOf(1800123456000L),snapshot.sevenDays().resetAt());
        assertTrue(snapshot.canRedeem(NOW));
        assertNull(snapshot.creditId(NOW));
    }

    @Test public void unknownFieldsNeverBecomeFullQuotaOrTokenExpiry() {
        String usage = encode(object("plan_type","free","rate_limit",object(
                "primary_window",object("limit_window_seconds",18000,"used_percent",111,"reset_at",1800000000L),
                "secondary_window",object("limit_window_seconds",300,"used_percent",40,"reset_at",1800000001L))));
        var snapshot=fetch(usage,"{}","{\"plan_type\":\"plus\",\"active_until\":\"2026-12-01T00:00:00Z\"}");
        assertEquals("free",snapshot.plan());
        assertNull(snapshot.subscriptionExpiresAt());
        assertNull(snapshot.fiveHours().remainingPercent());
        assertEquals(Long.valueOf(1800000000000L),snapshot.fiveHours().resetAt());
        assertNull(snapshot.sevenDays());
        assertNull(snapshot.availableCredits());
        assertFalse(snapshot.canRedeem(NOW));
        var partial=fetch("{}","{}","{\"expiry\":\"2026-12-05T00:00:00Z\",\"active_until\":\"invalid\"}");
        assertEquals("plus",partial.plan());
        assertTrue(partial.planFromAuthorization());
        assertNull(partial.subscriptionExpiresAt());
    }

    @Test public void workspaceSubscriptionStartIsOnlyReadFromMatchingChronologicalSubscription() {
        String usage="{\"plan_type\":\"business\"}";
        String matching="{\"plan_type\":\"business\",\"active_start\":\"2026-12-01T00:00:00Z\",\"active_until\":\"2026-12-31T00:00:00Z\"}";
        long DecemberStart=Instant.parse("2026-12-01T00:00:00Z").toEpochMilli();
        long DecemberEnd=Instant.parse("2026-12-31T00:00:00Z").toEpochMilli();
        assertEquals(Long.valueOf(DecemberStart),fetch(usage,"{}",matching).subscriptionStartsAt());
        assertNull(fetch("{\"plan_type\":\"plus\"}","{}",matching).subscriptionStartsAt());
        assertNull(fetch("{\"plan_type\":\"free\"}","{}",matching).subscriptionStartsAt());
        var reversed=fetch(usage,"{}",matching.replace("2026-12-01","2027-01-01"));
        assertNull(reversed.subscriptionStartsAt());
        assertEquals(Long.valueOf(DecemberEnd),reversed.subscriptionExpiresAt());
        var missing=fetch(usage,"{}","{\"plan_type\":\"business\",\"issued_at\":\"2026-12-01T00:00:00Z\"}");
        assertNull(missing.subscriptionStartsAt());
        assertEquals(Long.valueOf(DecemberStart),fetch("{\"plan_type\":\"business_premium\"}","{}",matching).subscriptionStartsAt());
        assertEquals(Long.valueOf(DecemberStart),fetch("{\"plan_type\":\"team\"}","{}",matching).subscriptionStartsAt());
        assertEquals(Long.valueOf(DecemberStart),fetch("{\"plan_type\":\"self_serve_business_usage_based\"}","{}",matching).subscriptionStartsAt());
        assertTrue(AccountDashboard.isWorkspacePlan("Business Premium"));
        assertTrue(AccountDashboard.isWorkspacePlan("edu_plus"));
        assertTrue(AccountDashboard.isWorkspacePlan("sci_plus"));
        assertTrue(AccountDashboard.isWorkspacePlan("hc"));
        assertFalse(AccountDashboard.isWorkspacePlan("plus"));
        var exactStandard = fetch("{\"plan_type\":\"business_standard\"}","{}",
                matching.replace("business","business_premium"));
        assertEquals("business_standard",exactStandard.plan());
        assertNull(exactStandard.subscriptionStartsAt());
        assertEquals("business_premium", fetch("{\"plan_type\":\"self_serve_business_prolite\"}","{}",matching).plan());
    }

    @Test public void workspaceEntitlementIsReadOnlyFromTheExactSelectedWorkspace() {
        String usage="{\"plan_type\":\"business\"}";
        String subscription="{\"plan_type\":\"business\",\"active_until\":\"2026-12-31T00:00:00Z\"}";
        String expiry="2027-01-07T18:00:00+08:00";
        long timestamp=Instant.parse("2027-01-07T10:00:00Z").toEpochMilli();
        var matching=object("account",object("account_id","acct-demo"),"entitlement",object("expires_at",expiry));
        var other=object("account",object("account_id","other"),"entitlement",object("expires_at",expiry));
        String workspaces=encode(object("accounts",object("default",other,"other",other,"acct-demo",matching)));
        var correct=fetch(usage,"{}",subscription,workspaces);
        assertEquals(Long.valueOf(timestamp),correct.workspaceEntitlementExpiresAt());
        assertNotEquals(correct.subscriptionExpiresAt(),correct.workspaceEntitlementExpiresAt());
        assertNull(fetch(usage,"{}",subscription,encode(object("accounts",object("default",matching,"other",matching))))
                .workspaceEntitlementExpiresAt());
        var nestedMismatch=fetch(usage,"{}",subscription,encode(object("accounts",object("acct-demo",other))));
        assertNull(nestedMismatch.workspaceEntitlementExpiresAt());
        assertEquals(correct.subscriptionExpiresAt(),nestedMismatch.subscriptionExpiresAt());
        var malformedAccount=object("account","acct-demo","entitlement",object("expires_at",expiry));
        var absentNestedId=object("account",object("account_id",null),"entitlement",object("expires_at",expiry));
        assertNull(fetch(usage,"{}",subscription,encode(object("accounts",object("acct-demo",malformedAccount))))
                .workspaceEntitlementExpiresAt());
        assertNull(fetch(usage,"{}",subscription,encode(object("accounts",object("acct-demo",absentNestedId))))
                .workspaceEntitlementExpiresAt());
        var ownerMismatch=fetch(usage,"{}",subscription,encode(object("email","other@example.com","accounts",object("acct-demo",matching))));
        assertNull(ownerMismatch.workspaceEntitlementExpiresAt());
        assertEquals(correct.subscriptionExpiresAt(),ownerMismatch.subscriptionExpiresAt());
        assertNull(fetch(usage,"{}",subscription,workspaces.replace(expiry,"unknown")).workspaceEntitlementExpiresAt());
        assertNull(fetch("{\"plan_type\":\"pro\"}","{}",subscription,workspaces).workspaceEntitlementExpiresAt());
    }

    @Test public void workspaceEntitlementAloneMakesTheReadUsableWithoutOverridingAuthorization() {
        OAuthLogin login=new OAuthLogin(OAuthLogin.Provider.OPENAI,"alice@example.com");
        String claims=encode(object("email","alice@example.com","https://api.openai.com/auth",
                object("chatgpt_account_id","acct-demo","chatgpt_plan_type","business")));
        String id="header."+Base64.getUrlEncoder().withoutPadding().encodeToString(claims.getBytes(StandardCharsets.UTF_8))+".synthetic";
        var credential=login.parseTokens(encode(object("access_token","synthetic","refresh_token","synthetic-refresh",
                "id_token",id,"expires_in",3600)),NOW);
        String workspace=encode(object("accounts",object("acct-demo",object("entitlement",
                object("expires_at","2026-12-31T00:00:00Z")))));
        var result=AccountDashboard.read(credential,new AccountDashboard.Request(()->true),()->NOW,(path,body,auth,request)->{
            if (path.equals(WORKSPACES)) return workspace;
            throw new IOException("synthetic timeout");
        });
        assertNotNull(result.workspaceEntitlementExpiresAt());
        assertEquals(AccountDashboard.ReadState.READY,result.readState());
        var denied=AccountDashboard.read(credential,new AccountDashboard.Request(()->true),()->NOW,(path,body,auth,request)->{
            if (path.equals(USAGE)) throw new AccountDashboard.AuthorizationRequired();
            if (path.equals(WORKSPACES)) throw new AssertionError("workspace lookup after authorization refusal");
            throw new IOException("synthetic timeout");
        });
        assertNull(denied.workspaceEntitlementExpiresAt());
        assertEquals(AccountDashboard.ReadState.REAUTHENTICATE,denied.readState());
    }

    @Test public void wholeWorkspacePremiumBillingDoesNotReplaceLiveBusinessPlan() {
        String usage="{\"plan_type\":\"business\"}";
        String expired="{\"plan_type\":\"business_premium\",\"active_start\":\"2026-11-01T00:00:00Z\",\"active_until\":\"2026-12-03T00:00:00Z\"}";
        var ended=fetch(usage,"{}",expired);
        assertEquals("business",ended.plan());
        assertEquals(Long.valueOf(Instant.parse("2026-11-01T00:00:00Z").toEpochMilli()),ended.subscriptionStartsAt());
        assertEquals(Long.valueOf(NOW),ended.subscriptionExpiresAt());
        assertEquals("business",fetch(usage,"{}",expired.replace("2026-12-03","2026-12-04")).plan());
        assertEquals("enterprise",fetch("{\"plan_type\":\"enterprise\"}","{}",expired).plan());
    }

    @Test public void prefersVerifiedUsageThenWorkspaceThenExactGrantAndKeepsUnscopedPremiumGeneric() {
        String exactTeam = encode(object("accounts", List.of(object("id","acct-demo","plan_type","team"))));
        String ownerBilling="{\"plan_type\":\"business_premium\"}";
        var exactUsage=fetch("{\"plan_type\":\"self_serve_business_prolite\"}","{}",ownerBilling,"{}",exactTeam);
        assertEquals("business_premium",exactUsage.plan());
        assertFalse(exactUsage.planFromAuthorization());
        var exactWorkspace=fetch("{}","{}",ownerBilling,"{}",exactTeam);
        assertEquals("team",exactWorkspace.plan());
        assertFalse(exactWorkspace.planFromAuthorization());
        var billingDoesNotReplaceExactGrant=fetch("{}","{}",ownerBilling);
        assertEquals("plus",billingDoesNotReplaceExactGrant.plan());
        assertTrue(billingDoesNotReplaceExactGrant.planFromAuthorization());
        assertEquals("premium",fetch("{\"plan_type\":\"premium\"}","{}","{}").plan());
        assertEquals("business_premium",fetch("{\"plan_type\":\"premium\"}","{}","{}","{}",exactTeam).plan());
        String otherTeam=encode(object("accounts",List.of(object("id","other","plan_type","team")),"default_account_id","other"));
        assertEquals("premium",fetch("{\"plan_type\":\"premium\"}","{}","{}","{}",otherTeam).plan());
        var login=new OAuthLogin(OAuthLogin.Provider.OPENAI,"alice@example.com");
        Map<String,Object> response=map(decode(OAuthLoginTest.tokens(login.provider)));
        String accessClaims=encode(object("https://api.openai.com/auth",object("chatgpt_account_id","acct-demo",
                "chatgpt_user_id","user-demo","chatgpt_plan_type","self_serve_business_prolite")));
        response.put("access_token","header."+Base64.getUrlEncoder().withoutPadding().encodeToString(
                accessClaims.getBytes(StandardCharsets.UTF_8))+".synthetic");
        var exactGrant=login.parseTokens(encode(response),NOW);
        assertEquals("business_premium",AccountDashboard.authorizationPlan(exactGrant));
    }

    @Test public void currentWorkspaceIgnoresAlternatesDefaultsAndAmbiguousSelectedRows() {
        var current = object("id","acct-demo","name","Current team","structure","workspace","plan_type","business_standard");
        var alternate = object("id","alt","name","Alternate","structure","workspace","can_access_with_session",false);
        String memberships = encode(object("accounts", List.of(current,alternate),
                "default_account_id","alt","account_ordering",List.of("alt","acct-demo")));
        String legacy = encode(object("accounts",object(
                "acct-demo",object("account",object("account_id","acct-demo","name","Old name","account_user_role","account-owner",
                        "seat_type","standard","account_user_id","user-demo__acct-demo")),
                "legacy",object("account",object("account_id","legacy","name","Legacy workspace")),
                "mismatch",object("account",object("account_id","different")),
                "default",object("account",object("account_id","default","name","Placeholder")))));
        var snapshot = fetch("{}","{}","{}",legacy,memberships);
        assertEquals("acct-demo",snapshot.selectedWorkspace().id());
        assertEquals("Current team",snapshot.selectedWorkspace().name());
        assertEquals("owner",snapshot.selectedWorkspace().role());
        assertEquals("standard",snapshot.selectedWorkspace().seat());
        assertEquals("business_standard",snapshot.plan());
        var omitted = fetch("{}","{}","{}","{}",encode(object("accounts",List.of(alternate),"default_account_id","alt")));
        assertEquals("acct-demo",omitted.selectedWorkspace().id());
        assertTrue(omitted.selectedWorkspace().name().isEmpty());
        assertEquals("plus",omitted.plan());
        var mismatched = fetch("{}","{}","{}",legacy,encode(object("user_id","wrong-person","accounts",List.of(current))));
        assertEquals("Old name",mismatched.selectedWorkspace().name());
        var duplicated = fetch("{}","{}","{}",legacy,encode(object("accounts",List.of(current,current,alternate))));
        assertEquals("Old name",duplicated.selectedWorkspace().name());
        var wrongMember = fetch("{}","{}","{}",legacy.replace("user-demo__acct-demo","another-user__acct-demo"),memberships);
        assertEquals("Current team",wrongMember.selectedWorkspace().name());
        assertTrue(wrongMember.selectedWorkspace().role().isEmpty());
        assertTrue(wrongMember.selectedWorkspace().seat().isEmpty());
    }

    @Test public void billingSignalsStayTypedAndExactToSelectedWorkspace() {
        String next="2026-12-22T14:00:00+08:00", end="2026-12-22T19:00:00+08:00";
        var entitled = object("account",object("account_id","acct-demo"),"entitlement",
                object("has_active_subscription",true,"is_delinquent",false,"renews_at",next,"expires_at",end,"cancels_at",null),
                "last_active_subscription",object("will_renew",true,"purchase_origin_platform","chatgpt_web"));
        String legacy = encode(object("accounts",object("acct-demo",entitled)));
        var subscription = object("account_id","acct-demo","plan_type","business","is_active",true,
                "billing_period","monthly","billing_currency","USD");
        var returned = fetch("{\"plan_type\":\"business\"}","{}",encode(subscription),legacy);
        assertEquals(new AccountDashboard.Billing(true,true,false,"monthly","USD",
                Instant.parse("2026-12-22T06:00:00Z").toEpochMilli(),null,null,null,"chatgpt_web"),returned.billing());
        assertNotEquals(returned.workspaceEntitlementExpiresAt(),returned.billing().renewsAt());
        subscription.put("is_delinquent",true);
        subscription.put("grace_period_end_timestamp","2026-12-25T00:00:00Z");
        subscription.put("became_delinquent_timestamp","2026-12-10T00:00:00Z");
        subscription.put("will_renew",false);
        var overdue = fetch("{\"plan_type\":\"business\"}","{}",encode(subscription),legacy).billing();
        assertEquals(Boolean.FALSE,overdue.willRenew());
        assertEquals(Boolean.TRUE,overdue.delinquent());
        assertNull(overdue.renewsAt());
        assertEquals(Long.valueOf(Instant.parse("2026-12-25T00:00:00Z").toEpochMilli()),overdue.graceEndsAt());
        var conflict = fetch("{\"plan_type\":\"business\"}","{\"account_id\":\"unrelated\",\"available_count\":9}",
                encode(object("plan_type","plus","will_renew",true,"billing_period","monthly")),"{}");
        assertNull(conflict.billing());
        assertNull(conflict.availableCredits());
        assertEquals(AccountDashboard.ReadState.READY,conflict.readState());
        var malformed = fetch("{\"plan_type\":\"business\"}","{}",
                encode(object("plan_type","business","will_renew","false","is_active",1,"billing_currency","USA!",
                        "grace_period_end_timestamp","2026-12-25", "trial_end_timestamp","2026-12-25T00:00:00Z")));
        assertNull(malformed.billing());
    }

    @Test public void businessRefreshOnlyRequestsCurrentMemberAndValidatesTheExactIdentity() {
        String usage = "{\"plan_type\":\"team\"}";
        var selected = object("id","user-demo","account_user_id","user-demo__acct-demo","email","ALICE@example.com",
                "role","standard-user","seat_type","prolite");
        String page = encode(object("items",List.of(selected),"total",1));
        var match = fetch(usage,"{}","{}","{}","{}",page);
        assertEquals("member",match.selectedWorkspace().role());
        assertEquals("premium",match.selectedWorkspace().seat());
        assertEquals("team",match.plan());
        assertTrue(fetch(usage,"{}","{}","{}","{}",page.replace("user-demo__acct-demo","user-demo__other"))
                .selectedWorkspace().seat().isEmpty());
        assertTrue(fetch(usage,"{}","{}","{}","{}",page.replace("user-demo","other-user"))
                .selectedWorkspace().seat().isEmpty());
        assertTrue(fetch(usage,"{}","{}","{}","{}",encode(object("items",List.of(selected,selected))))
                .selectedWorkspace().seat().isEmpty());
        var noId = object("email","alice@example.com","role","standard-user","seat_type","prolite");
        assertEquals("premium",fetch(usage,"{}","{}","{}","{}",encode(object("items",List.of(noId))))
                .selectedWorkspace().seat());
        var denied=AccountDashboard.read(credential(),new AccountDashboard.Request(()->true),()->NOW,(path,body,auth,request)->{
            if (path.equals(USAGE)) return usage;
            if (path.equals(OWN_MEMBER)) throw new AccountDashboard.PermissionDenied();
            return "{}";
        });
        assertEquals(AccountDashboard.ReadState.READY,denied.readState());
        assertTrue(denied.selectedWorkspace().seat().isEmpty());
    }

    @Test public void membersAndInvoicesAreScopedIndependentAndOnlyRequestedOnDemand() {
        var auth=credential();
        var request=new AccountDashboard.Request(()->true);
        var member=object("id","user-demo","account_user_id","user-demo__acct-demo","email","alice@example.com",
                "name","Alice","role","standard-user","seat_type","prolite","created_time","2026-11-01T00:00:00Z");
        AccountDashboard.Transport denied=(path,body,selected,unused)->{throw new AccountDashboard.PermissionDenied();};
        var list=AccountDashboard.readMembers(auth,request,25,(path,body,selected,unused)->{
            assertEquals("/accounts/acct-demo/users?offset=25&limit=25&query=", path);
            assertNull(body);
            assertSame(auth,selected);
            return encode(object("items",List.of(member),"total",26,"offset",25));
        });
        assertEquals(AccountDashboard.DetailState.READY,list.state());
        assertTrue(list.members().get(0).self());
        assertEquals("premium",list.members().get(0).seat());
        assertEquals(Long.valueOf(26),list.total());
        assertEquals(AccountDashboard.DetailState.DENIED,AccountDashboard.readMembers(auth,request,0,denied).state());
        var wrongMember=object("id","user-demo","account_user_id","user-demo__other","email","alice@example.com");
        var wrong=AccountDashboard.readMembers(auth,request,0,(path,body,selected,unused)->
                encode(object("items",List.of(wrongMember),"total",1)));
        assertEquals(AccountDashboard.DetailState.UNAVAILABLE,wrong.state());
        assertTrue(wrong.members().isEmpty());
        var notOwner=new AccountDashboard.Workspace("acct-demo","Current","workspace","business",false,true,"member","");
        assertEquals(AccountDashboard.DetailState.OWNER_REQUIRED,AccountDashboard.readInvoices(auth,request,notOwner,
                (path,body,selected,unused)->{throw new AssertionError("member attempted owner billing");}).state());
        var owner=new AccountDashboard.Workspace("acct-demo","Current","workspace","business",false,true,"owner","");
        assertEquals(AccountDashboard.DetailState.DENIED,AccountDashboard.readInvoices(auth,request,owner,denied).state());
        var invoices=AccountDashboard.readInvoices(auth,request,owner,(path,body,selected,unused)->{
            assertEquals("/invoices?limit=4&account_id=acct-demo",path);
            assertNull(body);
            assertSame(auth,selected);
            return encode(object("data",List.of(
                    object("object","invoice","status","paid","currency","egp","amount_paid",12550,"created",1800000000L,
                            "customer_address","not for display","hosted_invoice_url","https://example.com/private"),
                    object("object","invoice","status","open","currency","jpy","amount_due",12550,"created",1800000001L),
                    object("object","invoice","status","paid","currency","isk","amount_paid",500,"created",1800000002L),
                    object("object","invoice","account_id","other","status","paid","currency","usd","amount_paid",900))));
        });
        assertEquals(AccountDashboard.DetailState.READY,invoices.state());
        assertEquals(List.of(new AccountDashboard.Invoice("paid","EGP","125.50",true,1800000000000L),
                new AccountDashboard.Invoice("open","JPY","12550",false,1800000001000L),
                new AccountDashboard.Invoice("paid","ISK","5.00",true,1800000002000L)),invoices.invoices());
    }

    @Test public void metadataCreditsAndLimitsAreIndependentOfResetCards() {
        String usage = encode(object("credits",object("has_credits",true,"unlimited",false,"balance","12.50"),
                "ordinary_usage_allowed",false,"rate_limit",object("allowed",false,"limit_reached",true),
                "spend_control",object("reached",true,"individual_limit",object("limit","10","used","9","remaining","1",
                        "unit","credits","remaining_percent",10,"reset_at",1800000000L)),
                "rate_limit_reached_type",object("type","workspace_member_usage_limit_reached"),
                "additional_rate_limits",List.of(object("limit_name","Feature quota","metered_feature","test_feature",
                        "rate_limit",object("primary_window",object("limit_window_seconds",900,"used_percent",30,"reset_at",1800000000L))))));
        var snapshot = fetch(usage,"{}","{}");
        var metadata = snapshot.usageMetadata();
        assertEquals(new AccountDashboard.CodexCredits(true,false,"12.50"),metadata.credits());
        assertEquals(new AccountDashboard.SpendControl(true,"10","9","1","credits",10L,1800000000000L),metadata.spendControl());
        assertEquals("workspace_member_usage_limit_reached",metadata.restriction());
        assertEquals(Boolean.FALSE,metadata.allowed());
        assertEquals(Boolean.TRUE,metadata.limitReached());
        assertEquals(Boolean.FALSE,metadata.ordinaryUsageAllowed());
        assertEquals(new AccountDashboard.Window(70.0,1800000000000L),metadata.additionalLimits().get(0).primary());
        assertNull(snapshot.availableCredits());
        assertFalse(snapshot.canRedeem(NOW));
        assertNull(fetch(encode(object("credits",object("has_credits","true","balance","0.50 USD"),
                "spend_control",object("individual_limit",object("remaining_percent",101)))), "{}", "{}").usageMetadata());
    }

    @Test public void distinguishesAvailableApplicableMissingAndExpiredCredits() {
        String usage=encode(object("rate_limit_reset_credits",object("available_count",3)));
        var countOnly=fetch(usage,"{}","{}");
        assertEquals(Long.valueOf(3),countOnly.availableCredits());
        assertTrue(countOnly.canRedeem(NOW));
        assertNull(countOnly.creditId(NOW));
        assertFalse(countOnly.canRedeem(NOW+AccountDashboard.MAX_RESET_SNAPSHOT_AGE));
        assertTrue(countOnly.hasAvailableCredit(NOW+AccountDashboard.MAX_RESET_SNAPSHOT_AGE));
        var unavailable=fetch(usage,"{\"available_count\":3,\"applicable_available_count\":0}","{}");
        assertFalse(unavailable.canRedeem(NOW));
        assertFalse(fetch(usage,"{\"available_count\":0}","{}").canRedeem(NOW));
        String detail=encode(object("available_count",2,"credits",Arrays.asList(
                object("id","expired","status","available","reset_type","codex_rate_limits","expires_at","2026-12-01T00:00:00Z"),
                object("id","eligible","status","available","reset_type","codex_rate_limits","expires_at","2026-12-31T00:00:00Z"))));
        var identified=fetch(usage,detail,"{}");
        assertEquals("eligible",identified.creditId(NOW));
        assertTrue(identified.canRedeem(NOW));
        assertFalse(identified.hasAvailableCredit(Instant.parse("2027-01-01T00:00:00Z").toEpochMilli()));
        assertFalse(fetch(usage,"{\"available_count\":2,\"credits\":[{\"id\":\"other\",\"status\":\"redeemed\",\"reset_type\":\"codex_rate_limits\"}]}","{}").canRedeem(NOW));
    }

    @Test public void readsOnlyTheSelectedAccountAndHandlesIndependentFailures() {
        assertThrows(IllegalArgumentException.class,()->fetch("{\"account_id\":\"other\"}","{}","{}"));
        assertThrows(IllegalArgumentException.class,()->fetch("{\"email\":\"other@example.com\"}","{}","{}"));
        var paths=new ArrayList<String>();
        var partial=AccountDashboard.read(credential(),new AccountDashboard.Request(()->true),()->NOW,(path,body,credential,request)->{
            paths.add(path);
            if (!path.equals(USAGE)) throw new AccountDashboard.AuthorizationRequired();
            return "{\"plan_type\":\"pro\",\"rate_limit_reset_credits\":{\"available_count\":1}}";
        });
        assertEquals(Arrays.asList(USAGE,CARDS,SUBSCRIPTION,MEMBERSHIPS,WORKSPACES),paths);
        assertEquals(AccountDashboard.ReadState.READY,partial.readState());
        assertEquals("pro",partial.plan());
        assertTrue(partial.canRedeem(NOW));
        var wrongSession=AccountDashboard.read(credential(),new AccountDashboard.Request(()->true),()->NOW,(path,body,credential,request)->{
            if (path.equals(USAGE)) throw new AccountDashboard.AuthorizationRequired();
            return "{\"available_count\":1}";
        });
        assertEquals(AccountDashboard.ReadState.REAUTHENTICATE,wrongSession.readState());
        assertFalse(wrongSession.canRedeem(NOW));
        var offline=AccountDashboard.read(credential(),new AccountDashboard.Request(()->true),()->NOW,(path,body,credential,request)->{
            throw new IOException();
        });
        assertEquals(AccountDashboard.ReadState.UNAVAILABLE,offline.readState());
        assertNull(offline.subscriptionExpiresAt());
    }

    @Test public void redemptionUsesOneRequestWithTheSuppliedIntentAndCard() throws Exception {
        var calls=new ArrayList<String>();
        var auth=credential();
        AccountDashboard.Transport service=(path,body,credential,request)->{
            assertSame(auth,credential);
            assertEquals(CARDS+"/consume",path);
            calls.add(body);
            if (calls.size()==1) throw new IOException("simulated lost response");
            return "{\"code\":\"already_redeemed\"}";
        };
        var request=new AccountDashboard.Request(()->true);
        assertThrows(IOException.class,()->AccountDashboard.redeem(auth,"intent-1","credit-1",request,service));
        assertEquals(1,calls.size());
        assertEquals(AccountDashboard.Redemption.ALREADY_REDEEMED,AccountDashboard.redeem(auth,"intent-1","credit-1",request,service));
        assertEquals(calls.get(0),calls.get(1));
        assertEquals(object("redeem_request_id","intent-1","credit_id","credit-1"),decode(calls.get(0)));
        assertEquals(AccountDashboard.Redemption.NOTHING_TO_RESET,AccountDashboard.redeem(auth,"intent-2",null,request,(path,body,credential,unused)->{
            assertEquals(object("redeem_request_id","intent-2"),decode(body));
            return "{\"code\":\"nothing_to_reset\"}";
        }));
        assertThrows(IOException.class,()->AccountDashboard.redeem(auth,"intent-3",null,request,
                (path,body,credential,unused)->"{\"code\":\"unknown\"}"));
    }

    @Test public void cancelsWhenTheOwnerChangesBeforeTheNextRequest() {
        AtomicBoolean current=new AtomicBoolean(true);
        List<String> paths=new ArrayList<>();
        var request=new AccountDashboard.Request(current::get);
        assertThrows(CancellationException.class,()->AccountDashboard.read(credential(),request,()->NOW,(path,body,credential,unused)->{
            paths.add(path);
            current.set(false);
            return "{}";
        }));
        assertEquals(List.of(USAGE),paths);
        request.cancel();
        assertThrows(CancellationException.class,()->AccountDashboard.redeem(credential(),"intent",null,request,
                (path,body,credential,unused)->{throw new AssertionError("cancelled task reached transport");}));
    }
}
