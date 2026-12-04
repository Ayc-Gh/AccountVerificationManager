using System;
using System.Collections.Generic;
using System.Net;
using System.IO;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using AccountSplit2FA;

internal static class OAuthTests
{
    private static int passed;
    private static void Check(bool value, string label) { if (!value) throw new Exception("FAIL: " + label); passed++; }
    private static void Reject(Action action, string label) { try { action(); } catch (FormatException) { passed++; return; } throw new Exception("FAIL: " + label); }
    private static string Jwt(object claims) { return "eyJhbGciOiJub25lIn0." + OAuthLogin.Base64Url(Encoding.UTF8.GetBytes(OAuthLogin.Json().Serialize(claims))) + ".synthetic"; }
    private static void RejectUsageIdentity(Action action, string label)
    {
        try { action(); } catch (UnauthorizedAccessException) { passed++; return; }
        throw new Exception("FAIL: " + label);
    }
    private static void CheckCodexUsage()
    {
        DateTime now = new DateTime(2030, 1, 1, 0, 0, 0, DateTimeKind.Utc);
        const string usage = "{\"plan_type\":\"team\",\"account_id\":\"acct-demo\",\"rate_limit\":{\"allowed\":true," +
            "\"primary_window\":{\"limit_window_seconds\":604800,\"used_percent\":5,\"reset_at\":1893542400}," +
            "\"secondary_window\":{\"limit_window_seconds\":18000,\"used_percent\":32.75,\"reset_at\":1893456001}}}";
        const string subscription = "{\"plan_type\":\"chatgptbusinesspremiumplan\",\"active_start\":\"2030-01-01T12:00:00+08:00\",\"active_until\":\"2030-02-01T12:00:00+08:00\"}";
        const string cards = "{\"available_count\":2,\"credits\":[" +
            "{\"id\":\"expired\",\"status\":\"available\",\"reset_type\":\"codex_rate_limits\",\"expires_at\":\"2029-12-01T00:00:00Z\"}," +
            "{\"id\":\"later\",\"status\":\"available\",\"reset_type\":\"codex_rate_limits\",\"expires_at\":\"2030-04-01T00:00:00Z\"}," +
            "{\"id\":\"earliest\",\"status\":\"available\",\"reset_type\":\"codex_rate_limits\",\"expires_at\":\"2030-03-01T00:00:00Z\"}]}";
        CodexUsageSnapshot parsed = CodexUsageClient.Parse(CodexUsageClient.JsonObject(usage), CodexUsageClient.JsonObject(subscription),
            CodexUsageClient.JsonObject(cards), now);
        Check(parsed.Plan == "Business", "paid workspace billing does not override the selected member's live Business plan");
        Check(parsed.SubscriptionStartsUtc == new DateTime(2030, 1, 1, 4, 0, 0, DateTimeKind.Utc) &&
            parsed.SubscriptionUntilUtc == new DateTime(2030, 2, 1, 4, 0, 0, DateTimeKind.Utc),
            "subscription start and expiry are separate authenticated RFC3339 times");
        Check(parsed.FiveHours.Remaining == 67.25m && parsed.OneWeek.Remaining == 95, "quota duration determines its label independently of slot position");
        Check(parsed.FiveHours.Display(now).Contains("00:00:01") && parsed.FiveHours.Display(now.AddSeconds(1)).Contains("已到"), "quota countdown reaches a refresh state");
        Check(parsed.AvailableCredits == 2 && parsed.CreditId == "earliest" && parsed.CanRedeem(now), "earliest valid card wins irrespective of quota remaining");
        CodexUsageSnapshot restricted = CodexUsageClient.Parse(CodexUsageClient.JsonObject(usage.Replace("team", "free")),
            CodexUsageClient.JsonObject(subscription), CodexUsageClient.JsonObject(cards.Replace("\"available_count\":2", "\"available_count\":2,\"applicable_available_count\":0")), now);
        Check(restricted.Plan == "Free" && !restricted.CanRedeem(now), "live Free wins and explicit applicability zero disables redemption");
        Check(!restricted.SubscriptionStartsUtc.HasValue && !restricted.SubscriptionUntilUtc.HasValue,
            "paid subscription dates do not attach to a conflicting live Free plan");
        CodexUsageSnapshot selfServe = CodexUsageClient.Parse(CodexUsageClient.JsonObject(usage.Replace("team", "self_serve_business_prolite")),
            CodexUsageClient.JsonObject(subscription), null, now);
        Check(selfServe.Plan == "Business Premium" && selfServe.SubscriptionStartsUtc == parsed.SubscriptionStartsUtc &&
            selfServe.SubscriptionUntilUtc == parsed.SubscriptionUntilUtc, "verified self-serve Business codes share the Business subscription family");
        CodexUsageSnapshot inverted = CodexUsageClient.Parse(CodexUsageClient.JsonObject(usage),
            CodexUsageClient.JsonObject(subscription.Replace("2030-01-01", "2030-03-01")), null, now);
        Check(!inverted.SubscriptionStartsUtc.HasValue && inverted.SubscriptionUntilUtc == parsed.SubscriptionUntilUtc,
            "impossible subscription start is discarded without removing an authenticated expiry");
        CodexUsageSnapshot malformedCard = CodexUsageClient.Parse(null, null, CodexUsageClient.JsonObject(
            "{\"available_count\":1,\"credits\":[{\"id\":\"card\",\"status\":\"available\",\"reset_type\":\"codex_rate_limits\",\"expires_at\":123}]}"), now);
        Check(!malformedCard.CanRedeem(now), "a detailed card with malformed expiry cannot be selected");
        CodexUsageSnapshot sparse = CodexUsageClient.Parse(CodexUsageClient.JsonObject(
            "{\"plan_type\":\"unknown\",\"rate_limit\":{\"primary_window\":{\"limit_window_seconds\":43200,\"used_percent\":15}}}"),
            CodexUsageClient.JsonObject("{\"plan_type\":\"chatgptplusplan\",\"expires_at\":\"2030-02-01T12:00:00Z\"}"), null, now);
        Check(sparse.Plan == "Plus" && !sparse.SubscriptionStartsUtc.HasValue && !sparse.SubscriptionUntilUtc.HasValue && sparse.FiveHours == null &&
            sparse.OneWeek == null && !sparse.CanRedeem(now), "missing known windows, explicit billing expiry and card inventory stay unknown");
        CheckWorkspaceExpiry(usage, subscription);

        OAuthLogin login = new OAuthLogin(LoginProvider.OpenAI, "alice@example.com");
        LoginCredential credential = login.ParseTokens(Tokens(), DateTime.UtcNow);
        List<string> paths = new List<string>();
        Guid requestId = Guid.NewGuid();
        CodexUsageClient client = new CodexUsageClient(delegate(LoginCredential active, string path, string data, CancellationToken token) {
            paths.Add(path);
            Check(ReferenceEquals(active, credential), "request uses the authenticated in-memory credential");
            if (path == CodexUsageClient.UsagePath) return usage;
            if (path == CodexUsageClient.ConsumePath) {
                Dictionary<string, object> intent = CodexUsageClient.JsonObject(data);
                Check(OAuthLogin.Str(intent, "redeem_request_id") == requestId.ToString("D") &&
                    OAuthLogin.Str(intent, "credit_id") == "earliest", "reset POST contains exactly the selected intent");
                return "{\"code\":\"already_redeemed\"}";
            }
            throw new UnauthorizedAccessException("synthetic restricted read");
        });
        CodexUsageSnapshot partial = client.Refresh(credential, CancellationToken.None);
        Check(partial.ReadUsage && !partial.ReadSubscription && !partial.ReadCredits && partial.FiveHours.Remaining == 67.25m,
            "restricted optional endpoints preserve authenticated quota data");
        Check(paths.Contains("/subscriptions?account_id=acct-demo") && paths.Contains(CodexUsageClient.CreditsPath) &&
            paths.Contains(CodexUsageClient.WorkspaceAccountsPath) && !paths.Contains(CodexUsageClient.ConsumePath),
            "workspace refresh reads current authorized account details without submitting a reset");
        Check(client.Redeem(credential, requestId, "earliest", CancellationToken.None) == CodexResetOutcome.AlreadyRedeemed, "already redeemed is an explicit result for a known intent");
        foreach (string invalid in new string[] { "{\"account_id\":123}", "{\"account_id\":\"other-account\"}", "{\"email\":\"other@example.com\"}", "{\"user_id\":\"other-user\"}" })
            RejectUsageIdentity(() => new CodexUsageClient((active, path, data, token) => invalid).Refresh(credential, CancellationToken.None),
                "mismatched or malformed provider identity rejects the snapshot");
        LoginCredential invalidHeader = new LoginCredential(LoginProvider.OpenAI, credential.Email, "bad\nheader", "", "", credential.AccountId,
            credential.UserId, "", credential.Created, credential.Expires, credential.ClientId);
        RejectUsageIdentity(() => client.Refresh(invalidHeader, CancellationToken.None), "invalid bearer never starts an account request");
    }
    private static void CheckWorkspaceExpiry(string usage, string subscription)
    {
        const string workspaceRows = "{\"account_ordering\":[\"other\",\"acct-demo\"],\"default_account_id\":\"other\",\"accounts\":{" +
            "\"other\":{\"account\":{\"account_id\":\"other\"},\"entitlement\":{\"expires_at\":\"2040-01-01T00:00:00Z\"}}," +
            "\"acct-demo\":{\"account\":{\"account_id\":\"acct-demo\"},\"entitlement\":{\"expires_at\":\"2030-03-04T18:00:00+08:00\"}}}}";
        DateTime expected = new DateTime(2030, 3, 4, 10, 0, 0, DateTimeKind.Utc);
        Dictionary<string, object> rows = CodexUsageClient.JsonObject(workspaceRows);
        Check(CodexUsageClient.WorkspaceEntitlementExpiry(rows, "acct-demo") == expected, "workspace expiry uses the exact selected map key");
        Check(!CodexUsageClient.WorkspaceEntitlementExpiry(rows, "missing").HasValue &&
            !CodexUsageClient.WorkspaceEntitlementExpiry(null, "acct-demo").HasValue, "default and other workspaces never supply missing dates");
        Check(!CodexUsageClient.WorkspaceEntitlementExpiry(CodexUsageClient.JsonObject(
            workspaceRows.Replace("\"account_id\":\"acct-demo\"", "\"account_id\":\"wrong\"")), "acct-demo").HasValue,
            "conflicting nested workspace ID invalidates only its optional expiry");
        Check(!CodexUsageClient.WorkspaceEntitlementExpiry(CodexUsageClient.JsonObject(
            workspaceRows.Replace("2030-03-04T18:00:00+08:00", "2030-03-04T18:00:00")), "acct-demo").HasValue,
            "workspace expiry with no timezone is not fabricated");
        foreach (string plan in new string[] { "TEAM", "self_serve_business_prolite", "SELF_SERVE_BUSINESS_USAGE_BASED", "ent26",
            "enterprise_cbp_automation", "enterprise_cbp_usage_based", "edu_plus", "edu_pro", "sci_plus" })
            Check(CodexUsageClient.IsWorkspacePlan(plan), "official workspace tier is recognized: " + plan);
        foreach (string plan in new string[] { "free", "plus", "PRO", "prolite" })
            Check(!CodexUsageClient.IsWorkspacePlan(plan), "personal tier is not treated as a workspace: " + plan);
        LoginCredential credential = new OAuthLogin(LoginProvider.OpenAI, "alice@example.com").ParseTokens(Tokens(), DateTime.UtcNow);
        bool workspaceRead = false;
        CodexUsageClient client = new CodexUsageClient((active, path, body, cancel) => {
            if (path == CodexUsageClient.WorkspaceAccountsPath) { workspaceRead = true; return workspaceRows; }
            return path == CodexUsageClient.UsagePath ? usage : path == CodexUsageClient.CreditsPath ? "{}" : subscription;
        });
        CodexUsageSnapshot snapshot = client.Refresh(credential, CancellationToken.None);
        Check(workspaceRead && snapshot.WorkspaceEntitlementUntilUtc == expected && snapshot.SubscriptionUntilUtc != expected,
            "authenticated request keeps entitlement expiry separate from subscription expiry");
        workspaceRead = false;
        Check(!client.Refresh(credential, CancellationToken.None, includeWorkspaceEntitlement: false).WorkspaceEntitlementUntilUtc.HasValue && !workspaceRead,
            "reset-related refresh can preserve its existing network paths");
        client = new CodexUsageClient((active, path, body, cancel) => {
            if (path == CodexUsageClient.WorkspaceAccountsPath) return workspaceRows.Insert(1, "\"account_id\":\"unrelated\",");
            return path == CodexUsageClient.UsagePath ? usage : path == CodexUsageClient.CreditsPath ? "{}" : subscription;
        });
        CodexUsageSnapshot conflictingRoot = client.Refresh(credential, CancellationToken.None);
        Check(!conflictingRoot.WorkspaceEntitlementUntilUtc.HasValue && conflictingRoot.SubscriptionUntilUtc == snapshot.SubscriptionUntilUtc &&
            conflictingRoot.FiveHours != null, "unrelated optional response owner hides the workspace date only");
        workspaceRead = false;
        client = new CodexUsageClient((active, path, body, cancel) => {
            if (path == CodexUsageClient.WorkspaceAccountsPath) workspaceRead = true;
            return path == CodexUsageClient.UsagePath ? usage.Replace("\"team\"", "\"free\"") : subscription;
        });
        Check(!client.Refresh(credential, CancellationToken.None).WorkspaceEntitlementUntilUtc.HasValue && workspaceRead,
            "a personal login never inherits details from a different workspace");
        const string ownMemberPath = "/accounts/acct-demo/users?offset=0&limit=4&query=alice%40example.com";
        client = new CodexUsageClient((active, path, body, cancel) => {
            if (path == ownMemberPath)
                return "{\"items\":[{\"id\":\"user-demo\",\"account_user_id\":\"user-demo__acct-demo\",\"email\":\"alice@example.com\"," +
                    "\"role\":\"standard-user\",\"seat_type\":\"prolite\"}]}";
            return path == CodexUsageClient.UsagePath ? usage : null;
        });
        CodexUsageSnapshot ownMembership = client.Refresh(credential, CancellationToken.None);
        Check(ownMembership.ReadWorkspace && ownMembership.Workspace.Role == "成员" && ownMembership.Workspace.SeatType == "Premium",
            "a verified current member supplies workspace details even when the workspace metadata is unavailable");
    }
    private static string AccessToken(string account, string user, string plan, DateTime expires)
    {
        return Jwt(new Dictionary<string, object> {
            { "exp", (long)(expires - new DateTime(1970, 1, 1, 0, 0, 0, DateTimeKind.Utc)).TotalSeconds },
            { "https://api.openai.com/auth", new Dictionary<string, object> {
                {"chatgpt_account_id", account}, {"chatgpt_user_id", user}, {"chatgpt_plan_type", plan}
            } }
        });
    }
    private static string TokenJson(string access, string rotated = "")
    {
        Dictionary<string, object> payload = new Dictionary<string, object> { { "access_token", access } };
        if (rotated.Length > 0) payload.Add("refresh_token", rotated);
        return OAuthLogin.Json().Serialize(payload);
    }
    private static void CheckScopedRefresh()
    {
        DateTime now = DateTime.UtcNow, future = now.AddHours(1);
        LoginCredential original = new OAuthLogin(LoginProvider.OpenAI, "alice@example.com").ParseTokens(Tokens(), now);
        string access = AccessToken("authorized-workspace", "user-demo", "self_serve_business_prolite", future);
        // Grant persisted by the prior build: access already belongs to the current workspace,
        // and the retained ID token belongs to the earlier workspace.
        LoginCredential prior = new LoginCredential(original.Provider, original.Email, access, original.Refresh, original.IdToken,
            "authorized-workspace", original.UserId, "self_serve_business_prolite", now, future, original.ClientId);
        Reject(() => prior.Export(false), "CPA export rejects an ID token from a different workspace than the retained grant");
        Reject(() => prior.Export(true), "sub2api export rejects an ID token from a different workspace than the retained grant");
        LoginCredential refreshed = OAuthLogin.ParseRefreshedOpenAi(prior,
            TokenJson(AccessToken(prior.AccountId, "user-demo", "plus", future), "rotated-fixture"), now);
        Check(refreshed.AccountId == prior.AccountId && refreshed.Plan == "plus" && refreshed.Refresh == "rotated-fixture" &&
            refreshed.IdToken == prior.IdToken && refreshed.Expires <= future,
            "refresh preserves the authorized workspace, adopts its new scoped plan, and rotates the refresh token");
        RejectUsageIdentity(() => OAuthLogin.ParseRefreshedOpenAi(prior, TokenJson(AccessToken("acct-demo", "user-demo", "plus", future)), now),
            "refresh never accepts access for a different workspace");
        RejectUsageIdentity(() => OAuthLogin.ParseRefreshedOpenAi(prior, TokenJson(AccessToken(prior.AccountId, "other-user", "plus", future)), now),
            "refresh never silently switches identity");
    }
    private static void CheckPersistentSession()
    {
        string dir = Path.Combine(Path.GetTempPath(), "avm-session-check-" + Guid.NewGuid().ToString("N"));
        string historyPath = Path.Combine(dir, "history.bin");
        HistoryStore history = new HistoryStore(historyPath);
        try {
            HistoryEntry entry;
            using (AccountData fixture = AccountParser.Parse("alice@example.com|SyntheticPassword|JBSWY3DPEHPK3PXP", "|"))
                entry = history.Record(fixture, false);
            DateTime now = DateTime.UtcNow;
            LoginCredential original = new OAuthLogin(LoginProvider.OpenAI, entry.Account).ParseTokens(Tokens(), now);
            int refreshCount = 0;
            LoginSessionStore store = new LoginSessionStore(historyPath, (current, cancellation) => {
                Interlocked.Increment(ref refreshCount);
                return OAuthLogin.ParseRefreshedOpenAi(current, TokenJson(AccessToken(current.AccountId, current.UserId, "plus", now.AddHours(3)),
                    "rotated-fixture"), now);
            });
            SavedLogin saved = store.SaveNew(entry, original);
            string file = Directory.GetFiles(historyPath + ".sessions", "*.bin")[0];
            Check(!Encoding.UTF8.GetString(File.ReadAllBytes(file)).Contains(original.Refresh) &&
                !Encoding.UTF8.GetString(File.ReadAllBytes(historyPath)).Contains(original.Access), "session credentials remain in a separate encrypted DPAPI file");
            Check(new LoginSessionStore(historyPath).Restore(entry, CancellationToken.None).Credential.Access == original.Access,
                "fresh login is restored from the same user's DPAPI session without network");
            Task<SavedLogin> first = Task.Run(() => store.Restore(entry, CancellationToken.None, original.Access));
            Task<SavedLogin> second = Task.Run(() => store.Restore(entry, CancellationToken.None, original.Access));
            Task.WaitAll(first, second);
            Check(refreshCount == 1 && first.Result.SessionId == saved.SessionId && second.Result.Credential.Refresh == "rotated-fixture",
                "concurrent token rejection serializes refresh and uses the first rotated credential");
            store.Remove(entry, first.Result.SessionId);
            Check(store.Restore(entry, CancellationToken.None) == null && !File.Exists(file) && !store.IsCurrent(entry, first.Result),
                "local logout removes the durable session and invalidates other same-session views");
            Check(store.Restore(entry, CancellationToken.None, first.Result.Credential.Access, first.Result.SessionId) == null && refreshCount == 1,
                "stale views cannot refresh a logged-out session");
            store.SaveNew(entry, original);
            HistoryEntry changed = history.ReplaceOtp(entry, "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ");
            Check(store.Restore(changed, CancellationToken.None) == null, "credentials edited in history cannot restore the old encrypted session");
            store.Prune(history.Entries, history.Find);
            Check(!File.Exists(file), "stale history binding is pruned from local session storage");
            HistoryEntry manual;
            using (AccountData fixture = AccountData.CreateAccountOnly(entry.Account, " exact|password "))
                manual = history.Record(fixture, false);
            store.SaveNew(manual, original);
            Check(new LoginSessionStore(historyPath).Restore(manual, CancellationToken.None).Credential.Access == original.Access &&
                store.Restore(changed, CancellationToken.None) == null, "an account without a verification key can restore only its own saved authorization");
        } finally {
            if (Directory.Exists(dir)) {
                string sessionFolder = historyPath + ".sessions";
                if (Directory.Exists(sessionFolder)) {
                    foreach (string file in Directory.GetFiles(sessionFolder)) File.Delete(file);
                    Directory.Delete(sessionFolder);
                }
                if (File.Exists(historyPath)) File.Delete(historyPath);
                Directory.Delete(dir);
            }
        }
    }
    private static Dictionary<string, object> PhoneClaims(string phone, object verified, string user)
    {
        var claims = new Dictionary<string, object> { { "https://api.openai.com/auth", new Dictionary<string, object> {
            { "chatgpt_account_id", "acct-phone" }, { "chatgpt_user_id", user }, { "chatgpt_plan_type", "plus" }
        } } };
        if (phone != null) claims.Add("phone_number", phone);
        if (verified != null) claims.Add("phone_number_verified", verified);
        return claims;
    }
    private static string PhoneTokens(string idPhone, object verified, string access = "synthetic-access", string user = "user-phone")
    {
        return OAuthLogin.Json().Serialize(new Dictionary<string, object> {
            { "access_token", access }, { "refresh_token", "synthetic-phone-refresh" }, { "expires_in", 3600 },
            { "id_token", Jwt(PhoneClaims(idPhone, verified, user)) }
        });
    }
    private static void CheckWebSignIn()
    {
        const string phone = "+12025550136", other = "+12025550155";
        DateTime now = DateTime.UtcNow;
        Check(OAuthLogin.IsPhoneAccount("+1 (202) 555-0136") && !OAuthLogin.IsPhoneAccount("2025550136") &&
            !OAuthLogin.IsPhoneAccount("+01 (202) 555-0136") && !OAuthLogin.IsPhoneAccount("+12025550136 ext. 2"),
            "login recognizes explicit international numbers without guessing a country or extension");
        var webEmail = new OAuthLogin(LoginProvider.OpenAI, "alice@example.com", false);
        var phoneFlow = new OAuthLogin(LoginProvider.OpenAI, "+1 (202) 555-0136", false);
        Check(!OAuthLogin.Query(new Uri(webEmail.AuthorizationUrl).Query).ContainsKey("login_hint") &&
            !OAuthLogin.Query(new Uri(phoneFlow.AuthorizationUrl).Query).ContainsKey("login_hint") &&
            OAuthLogin.Query(new Uri(new OAuthLogin(LoginProvider.OpenAI, "alice@example.com").AuthorizationUrl).Query)["login_hint"] == "alice@example.com",
            "official web login omits the hint for both email and phone records while autofill can use the email hint");
        Check(webEmail.ParseTokens(Tokens(), now).Email == "alice@example.com",
            "the official web flow binds a matching email regardless of the method selected on the provider page");
        Reject(() => webEmail.ParseTokens(Tokens().Replace("synthetic-access", Jwt(new Dictionary<string, object> {
            { "https://api.openai.com/profile", new Dictionary<string, object> { { "email", "alice@example.com" }, { "email_verified", false } } }
        })), now), "an explicitly unverified email cannot bind a saved email record");
        LoginCredential signedIn = phoneFlow.ParseTokens(PhoneTokens(phone, true), now);
        Check(signedIn.Email == "" && signedIn.VerifiedPhone == phone && signedIn.DisplayIdentity == phone &&
            signedIn.UserId == "user-phone" && !signedIn.CanExport, "verified phone-only authentication retains identity without manufacturing an email");
        Reject(() => signedIn.Export(false), "CPA requires a verified email to export");
        Reject(() => signedIn.Export(true), "sub2api requires a verified email to export");
        Reject(() => phoneFlow.ParseTokens(PhoneTokens(phone, false), now), "unverified phone cannot bind a local record");
        Reject(() => phoneFlow.ParseTokens(PhoneTokens(phone, "true"), now), "non-boolean verification claim is refused");
        Reject(() => phoneFlow.ParseTokens(PhoneTokens(other, true), now), "different verified phone cannot bind a local record");
        Reject(() => phoneFlow.ParseTokens(PhoneTokens(null, null), now), "a provider response without phone evidence cannot bind a number");
        Reject(() => phoneFlow.ParseTokens(PhoneTokens(phone, true, user: ""), now), "phone binding requires stable provider user identity");
        Reject(() => phoneFlow.ParseTokens(PhoneTokens(phone, true, Jwt(PhoneClaims(other, true, "user-phone"))), now),
            "conflicting phones on different tokens cannot bind a local record");
        Reject(() => phoneFlow.ParseTokens(Tokens(), now), "an email-only callback cannot silently attach to a phone record");
        LoginCredential refreshed = OAuthLogin.ParseRefreshedOpenAi(signedIn,
            TokenJson(AccessToken("acct-phone", "user-phone", "plus", now.AddHours(1))), now);
        Check(refreshed.VerifiedPhone == phone && refreshed.UserId == signedIn.UserId && refreshed.AccountId == signedIn.AccountId,
            "refresh without repeated phone claims preserves the verified number and the same user and workspace");
        RejectUsageIdentity(() => OAuthLogin.ParseRefreshedOpenAi(signedIn,
            TokenJson(AccessToken("acct-phone", "another-user", "plus", now.AddHours(1))), now), "phone refresh cannot change user");
        RejectUsageIdentity(() => OAuthLogin.ParseRefreshedOpenAi(signedIn,
            TokenJson(Jwt(PhoneClaims(other, true, "user-phone"))), now), "phone refresh rejects an explicit conflicting verified number");
        var usage = new CodexUsageClient((active, path, body, cancellation) => path == CodexUsageClient.UsagePath
            ? "{\"account_id\":\"acct-phone\",\"user_id\":\"user-phone\",\"email\":\"linked@example.com\",\"plan_type\":\"plus\"}" : "{}");
        Check(usage.Refresh(refreshed, CancellationToken.None).Plan == "Plus", "account information uses the authorized phone identity and exact workspace");
        var unboundUsage = new CodexUsageClient((active, path, body, cancellation) =>
            "{\"account_id\":\"acct-phone\",\"email\":\"unknown@example.com\",\"plan_type\":\"plus\"}");
        RejectUsageIdentity(() => unboundUsage.Refresh(refreshed, CancellationToken.None),
            "an email reported for a phone-only credential requires both the exact account and user");
        string directory = Path.Combine(Path.GetTempPath(), "avm-phone-session-check-" + Guid.NewGuid().ToString("N"));
        string historyPath = Path.Combine(directory, "history.bin");
        var history = new HistoryStore(historyPath);
        HistoryEntry record, another;
        using (AccountData data = AccountData.CreateAccountOnly("+1 (202) 555-0136", "")) record = history.Record(data, false);
        using (AccountData data = AccountData.CreateAccountOnly(other, "")) another = history.Record(data, false);
        try {
            var store = new LoginSessionStore(historyPath);
            store.SaveNew(record, signedIn);
            Check(new LoginSessionStore(historyPath).Restore(record, CancellationToken.None).Credential.VerifiedPhone == phone,
                "verified phone is protected by DPAPI and restored for its own record");
            RejectUsageIdentity(() => store.SaveNew(another, signedIn), "saved phone authorization cannot attach to another record");
            store.Remove(record, null);
        } finally {
            string sessions = historyPath + ".sessions";
            if (Directory.Exists(sessions)) {
                foreach (string file in Directory.GetFiles(sessions)) File.Delete(file);
                Directory.Delete(sessions);
            }
            if (File.Exists(historyPath)) File.Delete(historyPath);
            if (Directory.Exists(directory)) Directory.Delete(directory);
        }
    }
    private static string Tokens()
    {
        return OAuthLogin.Json().Serialize(new Dictionary<string, object> {
            { "access_token", "synthetic-access" }, { "refresh_token", "synthetic-refresh" }, { "expires_in", 3600 },
            { "id_token", Jwt(new Dictionary<string, object> {
                { "email", "alice@example.com" }, { "https://api.openai.com/auth", new Dictionary<string, object> {
                    { "chatgpt_account_id", "acct-demo" }, { "chatgpt_user_id", "user-demo" }, { "chatgpt_plan_type", "plus" }
                } }
            }) }
        });
    }
    private static void CheckOAuth()
    {
        LoginOAuthChecks();
        Uri allowed = new Uri("https://auth.openai.com/login");
        Check(OAuthLogin.AllowsFill(allowed), "exact official fill origin");
        foreach (string bad in new string[] {
            "http://auth.openai.com/login", "https://auth.openai.com.evil.invalid/login",
            "https://user@auth.openai.com/login", "https://auth.openai.com:8443/login",
            "https://accounts.google.com/", "file:///login"
        }) Check(!OAuthLogin.AllowsFill(new Uri(bad)), "untrusted origin never filled");
        OAuthLogin flow = new OAuthLogin(LoginProvider.OpenAI, "alice@example.com");
        string captured = null;
        using (var received = new ManualResetEvent(false))
        using (var server = new LoginCallbackServer(flow, value => { captured = value; received.Set(); }))
        using (var client = new WebClient()) {
            client.Proxy = null;
            string ok = client.DownloadString(flow.Redirect.Replace("localhost", "127.0.0.1") + "?code=synthetic&state=" + flow.State);
            Check(received.WaitOne(3000) && flow.ValidateCallback(captured) == "synthetic" && !ok.Contains("synthetic"),
                "actual loopback HTTP callback and no code reflection");
        }
        using (var reused = new LoginCallbackServer(new OAuthLogin(LoginProvider.OpenAI, ""), value => { }))
            Check(true, "callback port reusable after cancel");
    }
    private static void LoginOAuthChecks()
    {
        var flow = new OAuthLogin(LoginProvider.OpenAI, "alice@example.com");
        var other = new OAuthLogin(LoginProvider.OpenAI, "alice@example.com");
        Check(flow.State.Length == 43 && flow.Verifier.Length == 43 && flow.State != other.State && flow.Verifier != other.Verifier,
            "independent cryptographic state and verifier");
        Uri authorize = new Uri(flow.AuthorizationUrl);
        Dictionary<string, string> query = OAuthLogin.Query(authorize.Query);
        Check(authorize.GetLeftPart(UriPartial.Path) == "https://auth.openai.com/oauth/authorize" &&
            flow.TokenEndpoint == "https://auth.openai.com/oauth/token" && flow.Redirect == "http://localhost:1455/auth/callback",
            "the remaining route uses only OpenAI and its registered loopback address");
        Check(query["redirect_uri"] == flow.Redirect && query["code_challenge_method"] == "S256" &&
            query["state"] == flow.State && !flow.AuthorizationUrl.Contains(flow.Verifier), "authorization URL PKCE");
        string callback = flow.Redirect + "?code=demo%2Bcode&state=" + flow.State;
        Check(flow.ValidateCallback(callback) == "demo+code", "encoded callback");
        foreach (string bad in new string[] {
            "https://localhost:1455/auth/callback?code=demo&state=" + flow.State,
            callback.Replace("localhost", "localhost.evil.invalid"), callback.Replace("localhost", "127.0.0.1"),
            callback.Replace("localhost", "user@localhost"), callback + "#fragment", callback + "&state=" + flow.State,
            callback + "&code=other", callback.Replace(flow.State, other.State), flow.Redirect + "?state=" + flow.State,
            flow.Redirect + "?code=&state=" + flow.State, callback.Replace("/auth/callback", "/other"),
            callback.Replace(":1455", ":8888"), "demo", "", new string('x', 17000)
        }) Reject(() => flow.ValidateCallback(bad), "invalid callback rejected");
        Reject(() => flow.ValidateCallback(flow.Redirect + "?error=access_denied&state=" + flow.State), "denied authorization");
        Check(flow.IsDenial(flow.Redirect + "?error=access_denied&state=" + flow.State) &&
            !flow.IsDenial(flow.Redirect + "?error=access_denied&state=other"), "only current authorization denial accepted");
        Dictionary<string, object> exchange = flow.TakeExchange(callback);
        Check((string)exchange["code_verifier"] == flow.Verifier && (string)exchange["code"] == "demo+code" &&
            (string)exchange["client_id"] == flow.ClientId && (string)exchange["redirect_uri"] == flow.Redirect &&
            !exchange.ContainsKey("state"), "OpenAI token exchange is tied to the one-time callback");
        Reject(() => flow.TakeExchange(callback), "one-time code");
        string reply = Tokens();
        LoginCredential result = flow.ParseTokens(reply, DateTime.UtcNow);
        Check(result.Email == "alice@example.com" && result.Refresh.Length > 0 && result.Expires > result.Created,
            "complete real-shape token response");
        Dictionary<string, object> cpa = OAuthLogin.Json().DeserializeObject(result.Export(false)) as Dictionary<string, object>;
        Check((string)cpa["type"] == "codex" && (string)cpa["access_token"] == result.Access &&
            (string)cpa["refresh_token"] == result.Refresh && (string)cpa["account_id"] == result.AccountId, "CPA upstream schema");
        Dictionary<string, object> sub = OAuthLogin.Json().DeserializeObject(result.Export(true)) as Dictionary<string, object>;
        object[] accounts = sub["accounts"] as object[];
        Dictionary<string, object> account = accounts[0] as Dictionary<string, object>;
        Check((string)sub["type"] == "sub2api-data" && (int)sub["version"] == 1 &&
            (sub["proxies"] as object[]).Length == 0 && accounts.Length == 1, "sub2api native bundle");
        Check((string)account["platform"] == "openai" && (string)account["type"] == "oauth" &&
            (int)account["concurrency"] == 1, "sub2api OpenAI account schema");
        Dictionary<string, object> credentials = OAuthLogin.Obj(account, "credentials"), extra = OAuthLogin.Obj(account, "extra");
        Check(credentials["expires_at"] is string && (string)credentials["chatgpt_account_id"] == result.AccountId &&
            (string)extra["email"] == result.Email, "sub2api keeps RFC3339 expiry, account ID and email");
        string all = result.Export(false) + result.Export(true);
        Check(!all.Contains("password") && !all.Contains("otpauth") && !all.Contains("code_verifier") && !all.Contains("SyntheticPassword"),
            "export excludes history credentials and PKCE");
        Reject(() => new OAuthLogin(LoginProvider.OpenAI, "bob@example.com").ParseTokens(reply, DateTime.UtcNow), "wrong-account protection");
        Check(new OAuthLogin(LoginProvider.OpenAI, "ALICE@EXAMPLE.COM").ParseTokens(reply, DateTime.UtcNow).Email == "alice@example.com",
            "email case-insensitive");
        foreach (string bad in new string[] {
            "{}", "[]", "null", "{", reply.Replace("synthetic-refresh", ""), reply.Replace("3600", "0"),
            reply.Replace("3600", "-1"), reply.Replace("3600", "31536001"), PhoneTokens(null, null)
        }) Reject(() => flow.ParseTokens(bad, DateTime.UtcNow), "invalid token response");
        LoginCredential expired = flow.ParseTokens(reply, DateTime.UtcNow.AddDays(-2));
        Reject(() => expired.Export(false), "expired CPA refused");
        Reject(() => expired.Export(true), "expired sub2api refused");
    }
    public static void Main()
    {
        try {
            CheckWebSignIn();
            string fixtureRoot = AppDomain.CurrentDomain.BaseDirectory;
            File.WriteAllText(Path.Combine(fixtureRoot, "fill-openai.js"),
                LoginBrowser.FillScript("alice@example.com", " Synthetic\\\"Password ", "123456"), new UTF8Encoding(false));
            CheckOAuth();
            CheckCodexUsage();
            CheckScopedRefresh();
            CheckPersistentSession();
            Console.WriteLine("PASS: " + passed + " OAuth and account usage checks; PKCE, callbacks, identity, tokens, exports, quota and reset contracts.");
        } catch (Exception e) { Console.Error.WriteLine(e.GetType().Name + ": " + e.Message); Environment.ExitCode = 1; }
    }
}
