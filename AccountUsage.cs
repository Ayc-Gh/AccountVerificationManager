using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Net;
using System.Net.Cache;
using System.Text;
using System.Threading;

namespace AccountSplit2FA
{
    internal sealed class CodexUsageWindow
    {
        public readonly decimal? Remaining;
        public readonly DateTime? ResetAtUtc;

        public CodexUsageWindow(decimal? remaining, DateTime? resetAtUtc)
        {
            Remaining = remaining;
            ResetAtUtc = resetAtUtc;
        }

        public string Display(DateTime now)
        {
            return BalanceText + " · " + ResetText(now);
        }

        public string BalanceText
        {
            get {
                if (!Remaining.HasValue) return "剩余量未知";
                decimal balance = Remaining.Value;
                decimal rounded = Decimal.Round(balance, 2, MidpointRounding.AwayFromZero);
                if (rounded == 0 && balance > 0) return "剩余 <0.01%";
                // Keep the displayed percentage in the same band as the unrounded usage track.
                string relation = (rounded == 25 || rounded == 50) && balance < rounded ? "<" : "";
                return "剩余 " + relation + rounded.ToString("0.##", CultureInfo.InvariantCulture) + "%";
            }
        }

        public string ResetText(DateTime now)
        {
            if (!ResetAtUtc.HasValue) return "重置时间未知";
            if (ResetAtUtc.Value <= now) return "重置时间已到，请刷新";
            TimeSpan until = TimeSpan.FromSeconds(Math.Ceiling((ResetAtUtc.Value - now).TotalSeconds));
            string days = until.Days == 0 ? "" : until.Days + " 天 ";
            return days + until.ToString(@"hh\:mm\:ss", CultureInfo.InvariantCulture) + " 后重置";
        }
    }

    internal sealed class CodexWorkspace
    {
        public string Id, Name, Plan, Role, SeatType, Structure;
        public bool? IsDeactivated, CanAccessWithSession;

        public string DisplayName { get { return String.IsNullOrEmpty(Name) ? Id : Name; } }
    }

    internal enum CodexDetailState { Ready, Denied, Unavailable, OwnerRequired }

    internal sealed class CodexWorkspaceMember
    {
        public string Name, Role, SeatType;
        public bool IsCurrentUser;
    }

    internal sealed class CodexMemberPage
    {
        public CodexDetailState State;
        public int Offset;
        public int? Total;
        public bool HasMore;
        public IList<CodexWorkspaceMember> Members = Array.AsReadOnly(new CodexWorkspaceMember[0]);
    }

    internal sealed class CodexInvoice
    {
        public DateTime? CreatedUtc;
        public string Status, Amount;
    }

    internal sealed class CodexInvoicePage
    {
        public CodexDetailState State;
        public bool HasMore;
        public IList<CodexInvoice> Invoices = Array.AsReadOnly(new CodexInvoice[0]);
    }

    internal sealed class CodexUsageSnapshot
    {
        public string Plan, CreditId;
        public string BillingPeriod, BillingCurrency, CodexCreditBalance, UsageRestriction;
        public DateTime FetchedUtc;
        public DateTime? SubscriptionStartsUtc, SubscriptionUntilUtc, WorkspaceEntitlementUntilUtc, CreditUntilUtc;
        public DateTime? RenewsUtc, GracePeriodEndUtc;
        public CodexUsageWindow FiveHours, OneWeek;
        public int? AvailableCredits, ApplicableCredits;
        public bool? SubscriptionActive, AutoRenew, Delinquent, HasCodexCredits, UnlimitedCodexCredits;
        public bool ReadUsage, ReadSubscription, ReadCredits, ReadWorkspace, HasDetailedCards;
        public CodexWorkspace Workspace;

        public bool CanRedeem(DateTime now)
        {
            return AvailableCredits.GetValueOrDefault() > 0 &&
                (!ApplicableCredits.HasValue || ApplicableCredits.Value > 0) &&
                (!HasDetailedCards || !String.IsNullOrEmpty(CreditId)) &&
                (!CreditUntilUtc.HasValue || CreditUntilUtc.Value > now);
        }
    }

    internal enum CodexResetOutcome { Reset, NothingToReset, NoCredit, AlreadyRedeemed }

    internal sealed class CodexUsageClient
    {
        internal const string UsagePath = "/wham/usage";
        internal const string CreditsPath = "/wham/rate-limit-reset-credits";
        internal const string ConsumePath = CreditsPath + "/consume";
        internal const string WorkspaceAccountsPath = "/accounts/check/v4-2023-04-27";
        internal const string WorkspaceRosterPath = "/wham/accounts/check";
        private const int MemberPageSize = 25;
        private const int InvoicePageSize = 4;
        private const string AccountBase = "https://chatgpt.com/backend-api";
        private const int MaxResponseBytes = 1048576;
        private static readonly DateTime EpochUtc = new DateTime(1970, 1, 1, 0, 0, 0, DateTimeKind.Utc);
        private readonly Func<LoginCredential, string, string, CancellationToken, string> send;

        internal CodexUsageClient(Func<LoginCredential, string, string, CancellationToken, string> send = null)
        {
            this.send = send ?? Send;
        }

        internal CodexUsageSnapshot Refresh(LoginCredential credential, CancellationToken cancellation, bool includeWorkspaceEntitlement = true)
        {
            CheckCredential(credential);
            Dictionary<string, object> usage = ReadOptional(credential, UsagePath, cancellation, true);
            if (usage != null) CheckIdentity(usage, credential);
            Dictionary<string, object> subscription = ReadScopedOptional(credential,
                "/subscriptions?account_id=" + Uri.EscapeDataString(credential.AccountId), cancellation);
            Dictionary<string, object> credits = ReadScopedOptional(credential, CreditsPath, cancellation);
            DateTime checkedAt = DateTime.UtcNow;
            Dictionary<string, object> primary = includeWorkspaceEntitlement
                ? ReadScopedOptional(credential, WorkspaceRosterPath, cancellation) : null;
            Dictionary<string, object> legacy = includeWorkspaceEntitlement
                ? ReadScopedOptional(credential, WorkspaceAccountsPath, cancellation) : null;
            Dictionary<string, object> workspaceData = ExactWorkspaceEntry(legacy, credential.AccountId);
            CodexWorkspace selected = CurrentWorkspace(credential.AccountId, primary, workspaceData);
            CodexUsageSnapshot snapshot = Parse(usage, subscription, credits, checkedAt, selected, workspaceData, credential.Plan);
            snapshot.Workspace = selected ?? new CodexWorkspace { Id = credential.AccountId, Plan = snapshot.Plan };
            if (includeWorkspaceEntitlement && (IsWorkspacePlan(snapshot.Plan) || IsWorkspacePlan(snapshot.Workspace.Plan) ||
                String.Equals(snapshot.Workspace.Structure, "workspace", StringComparison.OrdinalIgnoreCase)) &&
                (String.IsNullOrEmpty(snapshot.Workspace.Role) || String.IsNullOrEmpty(snapshot.Workspace.SeatType)))
                EnrichCurrentMember(credential, snapshot.Workspace, cancellation);
            snapshot.ReadWorkspace = selected != null || workspaceData != null ||
                !String.IsNullOrEmpty(snapshot.Workspace.Role) || !String.IsNullOrEmpty(snapshot.Workspace.SeatType);
            cancellation.ThrowIfCancellationRequested();
            return snapshot;
        }

        internal CodexMemberPage ReadMemberPage(LoginCredential credential, int offset, CancellationToken cancellation)
        {
            var page = new CodexMemberPage { State = CodexDetailState.Unavailable, Offset = offset };
            if (offset < 0 || offset > 10000 || offset % MemberPageSize != 0) return page;
            if (credential == null || !WorkspaceId(credential.AccountId)) { page.State = CodexDetailState.Denied; return page; }
            Dictionary<string, object> response = ReadDetail(credential, MembersPath(credential, offset, MemberPageSize, ""), cancellation, out page.State);
            object[] rows = Rows(response, "items", MemberPageSize);
            if (rows == null) {
                if (page.State == CodexDetailState.Ready) page.State = CodexDetailState.Unavailable;
                return page;
            }
            int? returnedOffset = Count(response, "offset");
            if (returnedOffset.HasValue && returnedOffset.Value != offset) { page.State = CodexDetailState.Unavailable; return page; }
            var members = new List<CodexWorkspaceMember>();
            var seen = new HashSet<string>(StringComparer.Ordinal);
            foreach (object item in rows)
            {
                var row = item as Dictionary<string, object>;
                if (!MemberBelongsTo(row, credential.AccountId)) continue;
                string id = FirstNonempty(OAuthLogin.Str(row, "account_user_id"), OAuthLogin.Str(row, "id"));
                if (!HeaderValue(id, 512) || !seen.Add(id)) continue;
                members.Add(new CodexWorkspaceMember {
                    Name = FirstNonempty(SafeLabel(OAuthLogin.Str(row, "name"), 96), "未命名成员"),
                    Role = RoleLabel(OAuthLogin.Str(row, "role")),
                    SeatType = SeatLabel(OAuthLogin.Str(row, "seat_type")),
                    IsCurrentUser = IsCurrentMember(row, credential)
                });
            }
            page.Members = members.AsReadOnly();
            page.Total = Count(response, "total");
            page.HasMore = rows.Length > 0 && (page.Total.HasValue ? offset + rows.Length < page.Total.Value : rows.Length == MemberPageSize);
            return page;
        }

        internal CodexInvoicePage ReadInvoices(LoginCredential credential, CodexWorkspace workspace, CancellationToken cancellation)
        {
            var page = new CodexInvoicePage { State = CodexDetailState.OwnerRequired };
            if (credential == null || !WorkspaceId(credential.AccountId) || workspace == null ||
                workspace.Id != credential.AccountId || workspace.Role != "所有者")
                return page;
            string path = "/invoices?limit=" + InvoicePageSize.ToString(CultureInfo.InvariantCulture) +
                "&account_id=" + Uri.EscapeDataString(credential.AccountId);
            Dictionary<string, object> response = ReadDetail(credential, path, cancellation, out page.State);
            object[] rows = Rows(response, "data", InvoicePageSize);
            if (rows == null) {
                if (page.State == CodexDetailState.Ready) page.State = CodexDetailState.Unavailable;
                return page;
            }
            var invoices = new List<CodexInvoice>();
            foreach (object item in rows)
            {
                var row = item as Dictionary<string, object>;
                if (row == null || OAuthLogin.Str(row, "object") != "invoice") continue;
                string account = IdentityText(row, "account_id");
                if (account == null || (account.Length != 0 && account != credential.AccountId)) continue;
                string status = OAuthLogin.Str(row, "status");
                invoices.Add(new CodexInvoice { CreatedUtc = UnixDate(Number(row, "created")),
                    Status = InvoiceStatus(status), Amount = InvoiceAmount(row, status) });
            }
            page.Invoices = invoices.AsReadOnly();
            page.HasMore = Flag(response, "has_more") == true;
            return page;
        }

        private Dictionary<string, object> ReadDetail(LoginCredential credential, string path, CancellationToken cancellation, out CodexDetailState state)
        {
            state = CodexDetailState.Unavailable;
            try {
                CheckCredential(credential);
                cancellation.ThrowIfCancellationRequested();
                Dictionary<string, object> data = JsonObject(send(credential, path, null, cancellation));
                CheckIdentity(data, credential);
                cancellation.ThrowIfCancellationRequested();
                state = CodexDetailState.Ready;
                return data;
            } catch (UnauthorizedAccessException) { state = CodexDetailState.Denied; }
            catch (Exception error) {
                cancellation.ThrowIfCancellationRequested();
                if (!(error is WebException || error is IOException || error is FormatException)) throw;
            }
            return null;
        }

        private static string MembersPath(LoginCredential credential, int offset, int limit, string query)
        {
            return "/accounts/" + Uri.EscapeDataString(credential.AccountId) + "/users?offset=" +
                offset.ToString(CultureInfo.InvariantCulture) + "&limit=" + limit.ToString(CultureInfo.InvariantCulture) +
                "&query=" + Uri.EscapeDataString(query);
        }

        private static object[] Rows(Dictionary<string, object> response, string key, int limit)
        {
            object value;
            var items = response != null && response.TryGetValue(key, out value) ? value as object[] : null;
            return items != null && items.Length <= limit ? items : null;
        }

        private void EnrichCurrentMember(LoginCredential credential, CodexWorkspace workspace, CancellationToken cancellation)
        {
            string email = credential.Email.Trim();
            if (email.Length == 0 || email.Length > 254) return;
            CodexDetailState state;
            Dictionary<string, object> data = ReadDetail(credential, MembersPath(credential, 0, 4, email), cancellation, out state);
            object[] rows = Rows(data, "items", 4);
            if (state != CodexDetailState.Ready || rows == null) return;
            Dictionary<string, object> self = null;
            foreach (object item in rows)
            {
                var row = item as Dictionary<string, object>;
                if (!MemberBelongsTo(row, credential.AccountId) || !IsCurrentMember(row, credential)) continue;
                if (self != null) return;
                self = row;
            }
            if (self == null) return;
            workspace.Role = FirstNonempty(RoleLabel(OAuthLogin.Str(self, "role")), workspace.Role);
            workspace.SeatType = FirstNonempty(SeatLabel(OAuthLogin.Str(self, "seat_type")), workspace.SeatType);
        }

        private static bool MemberBelongsTo(Dictionary<string, object> row, string accountId)
        {
            if (row == null) return false;
            string scope = IdentityText(row, "account_id");
            string compound = IdentityText(row, "account_user_id");
            string id = IdentityText(row, "id");
            if (scope == null || compound == null || id == null || (scope.Length != 0 && scope != accountId)) return false;
            if (compound.Length == 0) return true;
            int delimiter = compound.LastIndexOf("__", StringComparison.Ordinal);
            return delimiter > 0 && compound.Substring(delimiter + 2) == accountId &&
                (id.Length == 0 || compound.Substring(0, delimiter) == id);
        }

        private static bool IsCurrentMember(Dictionary<string, object> row, LoginCredential credential)
        {
            string id = IdentityText(row, "id"), compound = IdentityText(row, "account_user_id"), email = IdentityText(row, "email");
            if (id == null || compound == null || email == null) return false;
            if (email.Length > 0 && credential.Email.Length > 0 && !String.Equals(email.Trim(), credential.Email.Trim(), StringComparison.OrdinalIgnoreCase)) return false;
            if (!String.IsNullOrEmpty(credential.UserId))
            {
                if (id.Length > 0 && id != credential.UserId) return false;
                if (compound.Length > 0 && compound != credential.UserId + "__" + credential.AccountId) return false;
                if (id == credential.UserId || compound.Length > 0) return true;
            }
            return email.Length > 0 && credential.Email.Length > 0;
        }

        private static string IdentityText(Dictionary<string, object> source, string key)
        {
            object value;
            if (!source.TryGetValue(key, out value) || value == null) return "";
            return value as string;
        }

        private static string InvoiceStatus(string status)
        {
            switch (status)
            {
                case "paid": return "已支付";
                case "open": return "待支付";
                case "draft": return "草稿";
                case "void": return "已作废";
                case "uncollectible": return "无法收款";
                default: return "未提供";
            }
        }

        private static string InvoiceAmount(Dictionary<string, object> row, string status)
        {
            string currency = CurrencyCode(OAuthLogin.Str(row, "currency"));
            decimal? amount = Number(row, status == "paid" ? "amount_paid" : "amount_due");
            if (currency.Length == 0 || currency == "XXX" || currency == "XTS" ||
                !amount.HasValue || amount.Value != Decimal.Truncate(amount.Value) || amount.Value < 0) return "";
            // Stripe stores invoice amounts in the currency's minor unit. ISK and UGX
            // retain two transport decimals, even though their charge units are whole.
            const string zero = " BIF CLP DJF GNF JPY KMF KRW MGA PYG RWF VND VUV XAF XOF XPF ";
            const string three = " BHD JOD KWD OMR TND ";
            int decimals = zero.Contains(" " + currency + " ") ? 0 : three.Contains(" " + currency + " ") ? 3 : 2;
            decimal divisor = decimals == 0 ? 1m : decimals == 3 ? 1000m : 100m;
            return currency + " " + (amount.Value / divisor).ToString("F" + decimals, CultureInfo.CurrentCulture);
        }

        private static string CurrencyCode(string text)
        {
            string value = text.Trim().ToUpperInvariant();
            if (value.Length != 3) return "";
            foreach (char c in value) if (c < 'A' || c > 'Z') return "";
            return value;
        }

        private Dictionary<string, object> ReadScopedOptional(LoginCredential credential, string path, CancellationToken cancellation)
        {
            Dictionary<string, object> response = ReadOptional(credential, path, cancellation);
            if (response == null) return null;
            try { CheckIdentity(response, credential); }
            catch (UnauthorizedAccessException) { return null; }
            return response;
        }

        internal CodexResetOutcome Redeem(LoginCredential credential, Guid requestId, string creditId, CancellationToken cancellation)
        {
            CheckCredential(credential);
            if (requestId == Guid.Empty) throw new ArgumentException("重置请求缺少标识。");
            Dictionary<string, object> body = new Dictionary<string, object> { { "redeem_request_id", requestId.ToString("D") } };
            if (!String.IsNullOrEmpty(creditId)) body.Add("credit_id", creditId);
            Dictionary<string, object> response = JsonObject(send(credential, ConsumePath, OAuthLogin.Json().Serialize(body), cancellation));
            CheckIdentity(response, credential);
            switch (OAuthLogin.Str(response, "code"))
            {
                case "reset": return CodexResetOutcome.Reset;
                case "nothing_to_reset": return CodexResetOutcome.NothingToReset;
                case "no_credit": return CodexResetOutcome.NoCredit;
                case "already_redeemed": return CodexResetOutcome.AlreadyRedeemed;
                default: throw new FormatException("官方服务未返回可确认的重置结果。");
            }
        }

        private Dictionary<string, object> ReadOptional(LoginCredential credential, string path, CancellationToken cancellation, bool checkAuthorization = false)
        {
            cancellation.ThrowIfCancellationRequested();
            try { return JsonObject(send(credential, path, null, cancellation)); }
            catch (UnauthorizedAccessException) { if (checkAuthorization) throw; return null; }
            catch (Exception error) {
                cancellation.ThrowIfCancellationRequested();
                if (!(error is WebException || error is IOException || error is FormatException)) throw;
                return null;
            }
        }

        private static void CheckCredential(LoginCredential credential)
        {
            if (credential == null || credential.Provider != LoginProvider.OpenAI || !HeaderValue(credential.AccountId, 256) ||
                !HeaderValue(credential.Access, 32768) || credential.Expires <= DateTime.UtcNow)
                throw new UnauthorizedAccessException("账号授权已失效，请重新登录。");
        }

        private static bool HeaderValue(string text, int maxLength)
        {
            if (String.IsNullOrEmpty(text) || text.Length > maxLength) return false;
            foreach (char c in text) if (c < 33 || c > 126) return false;
            return true;
        }

        private static void CheckIdentity(Dictionary<string, object> response, LoginCredential credential)
        {
            string accountId = IdentityValue(response, "account_id");
            string userId = IdentityValue(response, "user_id");
            string email = IdentityValue(response, "email");
            bool sameEmailOwner = credential.Email.Length > 0 || credential.VerifiedPhone.Length == 0
                ? String.Equals(email.Trim(), credential.Email.Trim(), StringComparison.OrdinalIgnoreCase)
                : accountId == credential.AccountId && userId == credential.UserId && userId.Length > 0;
            if ((!String.IsNullOrEmpty(accountId) && !String.Equals(accountId, credential.AccountId, StringComparison.Ordinal)) ||
                (!String.IsNullOrEmpty(userId) && !String.IsNullOrEmpty(credential.UserId) && !String.Equals(userId, credential.UserId, StringComparison.Ordinal)) ||
                (email.Length > 0 && !sameEmailOwner))
                throw new UnauthorizedAccessException("官方服务返回的账号与本次授权不一致，请重新登录。");
        }

        private static string IdentityValue(Dictionary<string, object> response, string key)
        {
            object value;
            if (!response.TryGetValue(key, out value) || value == null) return "";
            string text = value as string;
            if (String.IsNullOrWhiteSpace(text)) throw new UnauthorizedAccessException("官方服务返回的账号标识无效，请重新登录。");
            return text;
        }

        internal static Dictionary<string, object> JsonObject(string json)
        {
            try {
                Dictionary<string, object> value = OAuthLogin.Json().DeserializeObject(json) as Dictionary<string, object>;
                if (value != null) return value;
            } catch (ArgumentException) { }
            catch (InvalidOperationException) { }
            throw new FormatException("官方服务返回了无效数据。");
        }

        internal static CodexUsageSnapshot Parse(Dictionary<string, object> usage, Dictionary<string, object> subscription,
            Dictionary<string, object> credits, DateTime now)
        {
            return Parse(usage, subscription, credits, now, null, null, "");
        }

        internal static CodexUsageSnapshot Parse(Dictionary<string, object> usage, Dictionary<string, object> subscription,
            Dictionary<string, object> credits, DateTime now, CodexWorkspace workspace,
            Dictionary<string, object> workspaceData, string grantPlan)
        {
            CodexUsageSnapshot result = new CodexUsageSnapshot { FetchedUtc = now, ReadUsage = usage != null,
                ReadSubscription = subscription != null, ReadCredits = credits != null };
            string observedWorkspacePlan = workspace == null ? "" : workspace.Plan;
            bool businessContext = IsBusinessFamily(CleanPlan(observedWorkspacePlan)) || IsBusinessFamily(CleanPlan(grantPlan));
            string livePlan = ScopedPlan(OAuthLogin.Str(usage, "plan_type"), businessContext);
            string workspacePlan = ScopedPlan(observedWorkspacePlan, businessContext);
            string subscriptionPlan = ScopedPlan(OAuthLogin.Str(subscription, "plan_type"), businessContext);
            string authorizationPlan = ScopedPlan(grantPlan, businessContext);
            result.Plan = FirstNonempty(livePlan, workspacePlan, authorizationPlan, subscriptionPlan);
            ReadBilling(result, subscription, workspaceData, subscriptionPlan, now);
            Dictionary<string, object> limit = OAuthLogin.Obj(usage, "rate_limit");
            AddWindow(result, OAuthLogin.Obj(limit, "primary_window"));
            AddWindow(result, OAuthLogin.Obj(limit, "secondary_window"));
            Dictionary<string, object> extraCredits = OAuthLogin.Obj(usage, "credits");
            result.HasCodexCredits = Flag(extraCredits, "has_credits");
            result.UnlimitedCodexCredits = Flag(extraCredits, "unlimited");
            result.CodexCreditBalance = CreditBalance(extraCredits);
            result.UsageRestriction = RestrictionLabel(usage, limit);
            Dictionary<string, object> summary = OAuthLogin.Obj(usage, "rate_limit_reset_credits");
            result.AvailableCredits = Count(credits, "available_count") ?? Count(summary, "available_count");
            result.ApplicableCredits = Count(credits, "applicable_available_count") ?? Count(summary, "applicable_available_count");
            object items;
            if (credits != null && credits.TryGetValue("credits", out items) && items is object[])
            {
                object[] cards = (object[])items;
                result.HasDetailedCards = cards.Length > 0;
                foreach (object item in cards)
                {
                    Dictionary<string, object> card = item as Dictionary<string, object>;
                    string id = OAuthLogin.Str(card, "id"), expiresText = OAuthLogin.Str(card, "expires_at");
                    DateTime? expires = Rfc3339(expiresText);
                    object rawExpiry;
                    if (!HeaderValue(id, 256) || OAuthLogin.Str(card, "reset_type") != "codex_rate_limits" ||
                        OAuthLogin.Str(card, "status") != "available" ||
                        (card.TryGetValue("expires_at", out rawExpiry) && rawExpiry != null && !expires.HasValue) ||
                        (expires.HasValue && expires.Value <= now))
                        continue;
                    if (result.CreditId == null || (expires.HasValue && (!result.CreditUntilUtc.HasValue || expires.Value < result.CreditUntilUtc.Value)))
                    {
                        result.CreditId = id;
                        result.CreditUntilUtc = expires;
                    }
                }
            }
            return result;
        }

        private static void ReadBilling(CodexUsageSnapshot result, Dictionary<string, object> subscription,
            Dictionary<string, object> workspaceData, string subscriptionPlan, DateTime now)
        {
            // Seat tier and workspace subscription can differ within Business. This does
            // not allow billing to replace the live user's tier or a conflicting plan family.
            bool compatible = !String.Equals(result.Plan, "Free", StringComparison.OrdinalIgnoreCase) &&
                !String.Equals(subscriptionPlan, "Free", StringComparison.OrdinalIgnoreCase) &&
                (result.Plan.Length == 0 || subscriptionPlan.Length == 0 ||
                String.Equals(result.Plan, subscriptionPlan, StringComparison.OrdinalIgnoreCase) ||
                (IsBusinessFamily(result.Plan) && IsBusinessFamily(subscriptionPlan)));
            Dictionary<string, object> scopedSubscription = compatible ? subscription : null;
            result.SubscriptionStartsUtc = Rfc3339(OAuthLogin.Str(scopedSubscription, "active_start"));
            result.SubscriptionUntilUtc = Rfc3339(OAuthLogin.Str(scopedSubscription, "active_until"));
            if (result.SubscriptionStartsUtc > result.SubscriptionUntilUtc) result.SubscriptionStartsUtc = null;
            result.BillingPeriod = BillingPeriodLabel(OAuthLogin.Str(scopedSubscription, "billing_period"));
            result.BillingCurrency = CurrencyCode(OAuthLogin.Str(scopedSubscription, "billing_currency"));
            result.GracePeriodEndUtc = Rfc3339(OAuthLogin.Str(scopedSubscription, "grace_period_end_timestamp"));
            Dictionary<string, object> entitlement = OAuthLogin.Obj(workspaceData, "entitlement");
            Dictionary<string, object> lastSubscription = OAuthLogin.Obj(workspaceData, "last_active_subscription");
            result.WorkspaceEntitlementUntilUtc = Rfc3339(OAuthLogin.Str(entitlement, "expires_at"));
            result.SubscriptionActive = Flag(scopedSubscription, "is_active") ?? Flag(entitlement, "has_active_subscription");
            result.Delinquent = Flag(scopedSubscription, "is_delinquent") ?? Flag(entitlement, "is_delinquent");
            result.AutoRenew = Flag(scopedSubscription, "will_renew") ??
                (Flag(entitlement, "has_active_subscription") == true ? Flag(lastSubscription, "will_renew") : null);
            DateTime? renewal = Rfc3339(OAuthLogin.Str(entitlement, "renews_at"));
            object cancelsAt;
            bool scheduledCancellation = entitlement != null && entitlement.TryGetValue("cancels_at", out cancelsAt) && cancelsAt != null;
            if (renewal > now && !scheduledCancellation && result.AutoRenew == true && result.SubscriptionActive != false && result.Delinquent != true)
                result.RenewsUtc = renewal;
        }

        private static bool? Flag(Dictionary<string, object> data, string key)
        {
            object value;
            return data != null && data.TryGetValue(key, out value) && value is bool ? (bool?)value : null;
        }

        private static string RestrictionLabel(Dictionary<string, object> usage, Dictionary<string, object> limit)
        {
            Dictionary<string, object> reason = OAuthLogin.Obj(usage, "rate_limit_reached_type");
            switch (OAuthLogin.Str(reason, "type"))
            {
                case "rate_limit_reached": return "已达到 Codex 用量上限";
                case "workspace_owner_credits_depleted":
                case "workspace_member_credits_depleted": return "工作空间额外额度已用尽";
                case "workspace_owner_usage_limit_reached": return "已达到工作空间消费上限";
                case "workspace_member_usage_limit_reached": return "已达到成员消费上限";
            }
            if (Flag(OAuthLogin.Obj(usage, "spend_control"), "reached") == true) return "已达到消费上限";
            if (Flag(limit, "limit_reached") == true) return "已达到 Codex 用量上限";
            if (Flag(limit, "allowed") == false) return "当前用量不可用，服务端未提供原因";
            return Flag(limit, "allowed") == true ? "当前可用" : "";
        }

        private static string CreditBalance(Dictionary<string, object> credits)
        {
            decimal balance;
            string text = OAuthLogin.Str(credits, "balance");
            if (text.Length <= 48 && Decimal.TryParse(text, NumberStyles.AllowDecimalPoint, CultureInfo.InvariantCulture, out balance) && balance >= 0)
                return balance.ToString("0.############################", CultureInfo.InvariantCulture);
            return "";
        }

        private static string BillingPeriodLabel(string value)
        {
            switch (value.Trim().ToLowerInvariant())
            {
                case "month":
                case "monthly": return "按月";
                case "year":
                case "yearly":
                case "annual":
                case "annually": return "按年";
                default: return "";
            }
        }

        private static string FirstNonempty(params string[] values)
        {
            foreach (string value in values) if (!String.IsNullOrEmpty(value)) return value;
            return "";
        }

        private static bool IsBusinessFamily(string plan)
        {
            switch (plan.ToLowerInvariant())
            {
                case "team":
                case "business":
                case "business premium":
                case "business（按量）":
                case "self_serve_business_prolite":
                case "self_serve_business_usage_based": return true;
                default: return false;
            }
        }

        internal static bool IsWorkspacePlan(string plan)
        {
            string key = CleanPlan(plan);
            if (IsBusinessFamily(key)) return true;
            switch (key.ToLowerInvariant())
            {
                case "enterprise":
                case "ent26":
                case "hc":
                case "enterprise_cbp_automation":
                case "enterprise_cbp_usage_based":
                case "edu":
                case "education":
                case "edu_plus":
                case "edu_pro":
                case "sci":
                case "sci_plus": return true;
                default: return false;
            }
        }

        internal static CodexWorkspace CurrentWorkspace(string accountId, Dictionary<string, object> primary,
            Dictionary<string, object> legacyEntry)
        {
            if (!WorkspaceId(accountId)) return null;
            CodexWorkspace current = MappedWorkspace(accountId, ExactWorkspaceEntry(primary, accountId));
            if (current == null)
            {
                object[] rows = Rows(primary, "accounts", 1000);
                if (rows != null) foreach (object item in rows)
                {
                    var row = item as Dictionary<string, object>;
                    if (OAuthLogin.Str(row, "id") != accountId) continue;
                    string scope = IdentityText(row, "account_id");
                    if (scope == null || (scope.Length != 0 && scope != accountId)) continue;
                    if (current != null) { current = null; break; }
                    current = WorkspaceRow(accountId, row, row);
                }
            }
            CodexWorkspace extra = MappedWorkspace(accountId, legacyEntry);
            if (current == null) return extra;
            if (extra == null) return current;
            current.Name = FirstNonempty(current.Name, extra.Name);
            current.Plan = FirstNonempty(current.Plan, extra.Plan);
            current.Role = FirstNonempty(current.Role, extra.Role);
            current.SeatType = FirstNonempty(current.SeatType, extra.SeatType);
            current.Structure = FirstNonempty(current.Structure, extra.Structure);
            current.IsDeactivated = current.IsDeactivated == true || extra.IsDeactivated == true
                ? true : current.IsDeactivated ?? extra.IsDeactivated;
            current.CanAccessWithSession = current.CanAccessWithSession == false || extra.CanAccessWithSession == false
                ? false : current.CanAccessWithSession ?? extra.CanAccessWithSession;
            return current;
        }

        private static CodexWorkspace MappedWorkspace(string id, Dictionary<string, object> entry)
        {
            Dictionary<string, object> account = OAuthLogin.Obj(entry, "account");
            return OAuthLogin.Str(account, "account_id") == id ? WorkspaceRow(id, entry, account) : null;
        }

        private static bool WorkspaceId(string value)
        {
            return HeaderValue(value, 256) && !String.Equals(value, "default", StringComparison.OrdinalIgnoreCase);
        }

        private static CodexWorkspace WorkspaceRow(string id, Dictionary<string, object> entry,
            Dictionary<string, object> account)
        {
            return new CodexWorkspace {
                Id = id, Name = SafeLabel(OAuthLogin.Str(account, "name"), 140),
                Structure = SafeLabel(OAuthLogin.Str(account, "structure"), 32),
                Plan = CleanPlan(OAuthLogin.Str(account, "plan_type")),
                IsDeactivated = Flag(account, "is_deactivated"),
                CanAccessWithSession = Flag(entry, "can_access_with_session"),
                Role = RoleLabel(FirstNonempty(OAuthLogin.Str(account, "account_user_role"), OAuthLogin.Str(account, "role"))),
                SeatType = SeatLabel(FirstNonempty(OAuthLogin.Str(account, "assigned_seat_type"), OAuthLogin.Str(account, "seat_type")))
            };
        }

        private static string RoleLabel(string value)
        {
            switch (value.Trim().ToLowerInvariant())
            {
                case "owner":
                case "account-owner": return "所有者";
                case "admin":
                case "account-admin": return "管理员";
                case "member":
                case "account-member":
                case "standard-user": return "成员";
                case "analytics_viewer":
                case "analytics-viewer":
                case "account-analytics-viewer": return "分析查看者";
                default: return "";
            }
        }

        private static string SeatLabel(string value)
        {
            switch (value.Trim().ToLowerInvariant())
            {
                case "standard": return "Standard";
                case "prolite":
                case "self_serve_business_prolite":
                case "premium": return "Premium";
                case "codex": return "Codex";
                case "default": return "ChatGPT 席位";
                case "usage_based": return "按量席位";
                default: return "";
            }
        }

        private static string SafeLabel(string text, int limit)
        {
            if (text.Length > limit) return "";
            foreach (char c in text) if (Char.IsControl(c)) return "";
            return text.Trim();
        }

        private static Dictionary<string, object> ExactWorkspaceEntry(Dictionary<string, object> response, string accountId)
        {
            // Never substitute a default workspace. A mismatched or malformed account in this
            // optional reply leaves the already authenticated usage and subscription intact.
            if (!WorkspaceId(accountId)) return null;
            Dictionary<string, object> exact = OAuthLogin.Obj(OAuthLogin.Obj(response, "accounts"), accountId);
            if (exact == null) return null;
            object rawAccount;
            if (exact.TryGetValue("account", out rawAccount) && rawAccount != null)
            {
                Dictionary<string, object> account = rawAccount as Dictionary<string, object>;
                object rawIdentity;
                if (account == null || (account.TryGetValue("account_id", out rawIdentity) &&
                    !String.Equals(rawIdentity as string, accountId, StringComparison.Ordinal))) return null;
            }
            return exact;
        }

        internal static DateTime? WorkspaceEntitlementExpiry(Dictionary<string, object> response, string accountId)
        {
            return Rfc3339(OAuthLogin.Str(OAuthLogin.Obj(ExactWorkspaceEntry(response, accountId), "entitlement"), "expires_at"));
        }

        private static void AddWindow(CodexUsageSnapshot result, Dictionary<string, object> window)
        {
            decimal? seconds = Number(window, "limit_window_seconds");
            if (seconds != 18000 && seconds != 604800) return;
            decimal? used = Number(window, "used_percent");
            if (used < 0 || used > 100) used = null;
            DateTime? resetAt = UnixDate(Number(window, "reset_at"));
            CodexUsageWindow value = new CodexUsageWindow(used.HasValue ? (decimal?)(100 - used.Value) : null, resetAt);
            if (seconds == 18000 && result.FiveHours == null) result.FiveHours = value;
            if (seconds == 604800 && result.OneWeek == null) result.OneWeek = value;
        }

        private static int? Count(Dictionary<string, object> value, string key)
        {
            decimal? n = Number(value, key);
            return n.HasValue && n.Value == Decimal.Truncate(n.Value) && n.Value >= 0 && n.Value <= Int32.MaxValue ? (int?)n.Value : null;
        }

        private static DateTime? UnixDate(decimal? seconds)
        {
            return seconds.HasValue && seconds.Value == Decimal.Truncate(seconds.Value) && seconds.Value > 0 &&
                seconds.Value <= 253402300799m ? (DateTime?)EpochUtc.AddSeconds((long)seconds.Value) : null;
        }

        private static decimal? Number(Dictionary<string, object> value, string key)
        {
            object raw;
            if (value == null || !value.TryGetValue(key, out raw)) return null;
            if (raw is int || raw is long || raw is decimal) return Convert.ToDecimal(raw, CultureInfo.InvariantCulture);
            if (raw is double)
            {
                double number = (double)raw;
                if (!Double.IsNaN(number) && !Double.IsInfinity(number) && number >= -1e18 && number <= 1e18) return (decimal)number;
            }
            return null;
        }

        private static DateTime? Rfc3339(string text)
        {
            // Use only a subscription/card timestamp explicitly furnished by the backend.
            if (text.Length < 20 || text.Length > 64 || text[10] != 'T' ||
                !(text.EndsWith("Z", StringComparison.Ordinal) || text[text.Length - 6] == '+' || text[text.Length - 6] == '-')) return null;
            DateTimeOffset parsed;
            return DateTimeOffset.TryParse(text, CultureInfo.InvariantCulture, DateTimeStyles.None, out parsed) ? (DateTime?)parsed.UtcDateTime : null;
        }

        internal static string CleanPlan(string raw)
        {
            if (String.IsNullOrWhiteSpace(raw) || raw.Length > 42) return "";
            foreach (char c in raw) if (Char.IsControl(c)) return "";
            string name = raw.Trim();
            switch (name.ToLowerInvariant())
            {
                case "guest":
                case "unknown": return "";
                case "chatgptfreeplan":
                case "free_workspace":
                case "free": return "Free";
                case "chatgptgoplan":
                case "go": return "Go";
                case "chatgptplusplan":
                case "plus": return "Plus";
                case "prolite":
                case "pro lite":
                case "chatgptproliteplan": return "Pro Lite";
                case "promax":
                case "pro max":
                case "chatgptpromaxplan": return "Pro Max";
                case "chatgptproplan":
                case "pro": return "Pro";
                case "chatgptteamplan":
                case "chatgptbusinessplan":
                case "business_standard":
                case "business-standard":
                case "business standard":
                case "team":
                case "business": return "Business";
                case "business_premium":
                case "business-premium":
                case "business premium":
                case "self_serve_business_prolite":
                case "chatgptbusinesspremiumplan":
                case "chatgptbusinesspremium": return "Business Premium";
                case "self_serve_business_usage_based": return "Business（按量）";
                case "chatgptenterpriseplan":
                case "enterprise": return "Enterprise";
                case "chatgpteduplan":
                case "edu": return "Edu";
                default: return name;
            }
        }

        private static string ScopedPlan(string raw, bool businessContext)
        {
            return raw != null && String.Equals(raw.Trim(), "premium", StringComparison.OrdinalIgnoreCase)
                ? (businessContext ? "Business Premium" : "Premium") : CleanPlan(raw);
        }

        private static string Send(LoginCredential credential, string path, string json, CancellationToken cancellation)
        {
            cancellation.ThrowIfCancellationRequested();
            CheckCredential(credential);
            ServicePointManager.SecurityProtocol |= (SecurityProtocolType)3072;
            HttpWebRequest request = (HttpWebRequest)WebRequest.Create(AccountBase + path);
            request.Method = json == null ? "GET" : "POST";
            request.AllowAutoRedirect = false;
            bool isRoster = path == WorkspaceRosterPath || path == WorkspaceAccountsPath;
            bool isDetails = path.StartsWith("/invoices?", StringComparison.Ordinal) ||
                (path.StartsWith("/accounts/", StringComparison.Ordinal) && path.Contains("/users?"));
            request.Timeout = isRoster || isDetails ? 6500 : 10000;
            request.ReadWriteTimeout = request.Timeout;
            request.Accept = "application/json";
            if (json != null) { request.KeepAlive = false; request.AllowWriteStreamBuffering = false; }
            request.CachePolicy = new RequestCachePolicy(RequestCacheLevel.NoCacheNoStore);
            request.Headers[HttpRequestHeader.Authorization] = "Bearer " + credential.Access;
            request.Headers["ChatGPT-Account-Id"] = credential.AccountId;
            using (cancellation.Register(request.Abort))
            try {
                if (json != null)
                {
                    byte[] body = Encoding.UTF8.GetBytes(json);
                    request.ContentType = "application/json";
                    request.ContentLength = body.Length;
                    using (Stream output = request.GetRequestStream()) output.Write(body, 0, body.Length);
                }
                using (HttpWebResponse response = (HttpWebResponse)request.GetResponse())
                {
                    if (response.StatusCode != HttpStatusCode.OK) throw new IOException("官方服务未返回可读取的数据。");
                    using (Stream stream = response.GetResponseStream())
                    using (MemoryStream bytes = new MemoryStream())
                    {
                        byte[] buffer = new byte[4096]; int read;
                        while (stream != null && (read = stream.Read(buffer, 0, buffer.Length)) > 0)
                        {
                            if (bytes.Length + read > MaxResponseBytes) throw new FormatException("官方服务响应过大。");
                            bytes.Write(buffer, 0, read);
                        }
                        cancellation.ThrowIfCancellationRequested();
                        return Encoding.UTF8.GetString(bytes.ToArray());
                    }
                }
            } catch (WebException error) {
                using (HttpWebResponse response = error.Response as HttpWebResponse)
                {
                    cancellation.ThrowIfCancellationRequested();
                    if (response != null && (response.StatusCode == HttpStatusCode.Unauthorized ||
                        (isDetails && response.StatusCode == HttpStatusCode.Forbidden)))
                        throw new UnauthorizedAccessException("账号授权已失效，请重新登录。");
                }
                throw new IOException("暂时无法读取官方服务。");
            }
        }
    }
}
