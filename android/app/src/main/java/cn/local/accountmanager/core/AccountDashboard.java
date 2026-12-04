package cn.local.accountmanager.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import javax.net.ssl.HttpsURLConnection;
import static cn.local.accountmanager.core.LoginJson.*;

/** Read-only Codex account data, plus explicit redemption of a server-issued credit. */
public final class AccountDashboard {
    private static final String BACKEND = "https://chatgpt.com/backend-api";
    private static final String WORKSPACES = "/wham/accounts/check";
    private static final String LEGACY_WORKSPACES = "/accounts/check/v4-2023-04-27";
    private static final int MAX_RESPONSE_BYTES = 262144;
    private static final int MAX_WORKSPACES = 256;
    private static final int MEMBER_PAGE_SIZE = 25, OWN_MEMBER_LIMIT = 4, INVOICE_LIMIT = 4;
    private static final long FIVE_HOURS = 18000L, SEVEN_DAYS = 604800L, MAX_DATE = 253402300799999L;
    public static final long MAX_RESET_SNAPSHOT_AGE = 30000L;

    public record Window(Double remainingPercent, Long resetAt) {}
    public record Credit(String id, Long expiresAt) {
        boolean usableAt(long time) { return expiresAt == null || expiresAt > time; }
    }
    public record Workspace(String id, String name, String kind, String plan, Boolean deactivated,
                            Boolean canAccessWithSession, String role, String seat) {}
    public enum DetailState { READY, DENIED, UNAVAILABLE, OWNER_REQUIRED }
    public record Member(String id, String name, String email, String role, String seat, Long joinedAt,
                         Long deactivatedAt, boolean self) {}
    public record MembersPage(DetailState state, List<Member> members, Long total, int offset, int limit) {
        public MembersPage { members = Collections.unmodifiableList(new ArrayList<>(members)); }
    }
    public record Invoice(String status, String currency, String amount, boolean paidAmount, Long createdAt) {}
    public record InvoicesPage(DetailState state, List<Invoice> invoices) {
        public InvoicesPage { invoices = Collections.unmodifiableList(new ArrayList<>(invoices)); }
    }
    public record Billing(Boolean active, Boolean willRenew, Boolean delinquent, String cadence, String currency,
                          Long renewsAt, Long cancelsAt, Long graceEndsAt, Long delinquentSince,
                          String purchasePlatform) {}
    public record CodexCredits(Boolean hasCredits, Boolean unlimited, String balance) {}
    public record SpendControl(Boolean reached, String limit, String used, String remaining, String unit,
                               Long remainingPercent, Long resetAt) {}
    public record AdditionalLimit(String name, String feature, Window primary, Window secondary) {}
    public record UsageMetadata(CodexCredits credits, SpendControl spendControl, String restriction,
                                List<AdditionalLimit> additionalLimits, Boolean allowed, Boolean limitReached,
                                Boolean ordinaryUsageAllowed) {
        public UsageMetadata { additionalLimits = Collections.unmodifiableList(new ArrayList<>(additionalLimits)); }
    }
    public record Snapshot(String plan, boolean planFromAuthorization, Long subscriptionStartsAt, Long subscriptionExpiresAt,
                           Long workspaceEntitlementExpiresAt,
                           Window fiveHours, Window sevenDays,
                           Long availableCredits, Long applicableCredits, List<Credit> credits,
                           boolean creditsRead, long readAt, ReadState readState,
                           Workspace selectedWorkspace, Billing billing, UsageMetadata usageMetadata) {
        public Snapshot {
            credits = Collections.unmodifiableList(new ArrayList<>(credits));
        }
        public Snapshot(String plan, boolean planFromAuthorization, Long subscriptionStartsAt,
                        Long subscriptionExpiresAt, Long workspaceEntitlementExpiresAt, Window fiveHours,
                        Window sevenDays, Long availableCredits, Long applicableCredits, List<Credit> credits,
                        boolean creditsRead, long readAt, ReadState readState) {
            this(plan, planFromAuthorization, subscriptionStartsAt, subscriptionExpiresAt,
                    workspaceEntitlementExpiresAt, fiveHours, sevenDays, availableCredits, applicableCredits,
                    credits, creditsRead, readAt, readState, null, null, null);
        }

        public boolean hasAvailableCredit(long now) {
            return readState != ReadState.REAUTHENTICATE && creditsRead && availableCredits != null && availableCredits > 0
                    && (applicableCredits == null || applicableCredits > 0)
                    && (credits.isEmpty() || creditId(now) != null);
        }

        public boolean canRedeem(long now) {
            return hasAvailableCredit(now) && now >= readAt && now - readAt < MAX_RESET_SNAPSHOT_AGE;
        }

        public String creditId(long now) {
            for (Credit credit : credits) if (credit.usableAt(now)) return credit.id();
            return null;
        }
    }
    public enum ReadState { READY, UNAVAILABLE, REAUTHENTICATE }
    public enum Redemption { RESET, NOTHING_TO_RESET, NO_CREDIT, ALREADY_REDEEMED }
    private record ProviderRead(Map<String, Object> fields, ReadState state) {}
    private record DetailRead(DetailState state, Map<String, Object> fields) {}
    private static final ProviderRead UNAVAILABLE = new ProviderRead(Collections.emptyMap(), ReadState.UNAVAILABLE);
    static final class AuthorizationRequired extends IOException {}
    static final class PermissionDenied extends IOException {}

    /** One request at a time per task, cancelable when its owning login ends. */
    public static final class Request {
        private final BooleanSupplier current;
        private volatile boolean cancelled;
        private HttpsURLConnection connection;

        public Request(BooleanSupplier current) { this.current = Objects.requireNonNull(current); }

        public void cancel() {
            HttpsURLConnection pending;
            synchronized (this) { cancelled = true; pending = connection; }
            if (pending != null) pending.disconnect();
        }

        void verify() {
            if (cancelled || !current.getAsBoolean()) throw new CancellationException();
        }

        synchronized void attach(HttpsURLConnection next) {
            if (cancelled) throw new CancellationException();
            connection = next;
        }

        synchronized void detach(HttpsURLConnection completed) {
            if (connection == completed) connection = null;
        }
    }

    @FunctionalInterface
    interface Transport {
        String send(String path, String body, OAuthLogin.Credential credential, Request request) throws IOException;
    }

    private AccountDashboard() {}

    public static Snapshot read(OAuthLogin.Credential credential, Request request) {
        return read(credential, request, System::currentTimeMillis, AccountDashboard::send);
    }

    static Snapshot read(OAuthLogin.Credential credential, Request request, LongSupplier time, Transport transport) {
        requireOpenAi(credential);
        ProviderRead usage = readOptional("/wham/usage", credential, request, transport);
        checkOwner(usage.fields(), credential);
        ProviderRead detail = UNAVAILABLE, subscription = UNAVAILABLE, official = UNAVAILABLE, legacy = UNAVAILABLE;
        long checkedUsageAt = time.getAsLong();
        if (usage.state() != ReadState.REAUTHENTICATE) {
            detail = readOwned("/wham/rate-limit-reset-credits", credential, request, transport);
            checkedUsageAt = time.getAsLong();
            String subscriptionPath = "/subscriptions?" + OAuthLogin.form(object("account_id", credential.accountId));
            subscription = readOwned(subscriptionPath, credential, request, transport);
            official = readOwned(WORKSPACES, credential, request, transport);
            legacy = readOwned(LEGACY_WORKSPACES, credential, request, transport);
        }
        request.verify();
        Snapshot snapshot = parseSnapshot(credential, usage, detail, subscription, official.fields(), legacy.fields(),
                checkedUsageAt, time.getAsLong());
        Workspace workspace = snapshot.selectedWorkspace();
        if (snapshot.readState() != ReadState.REAUTHENTICATE && businessFamily(snapshot.plan())
                && !Boolean.TRUE.equals(workspace.deactivated()) && (workspace.role().isEmpty() || workspace.seat().isEmpty())
                && ManagedOpenAi.accountIdValue(credential.accountId) && emailKey(credential.email)) {
            Member own = readOwnMember(credential, request, transport);
            request.verify();
            if (own != null) return withCurrentMember(snapshot, own);
        }
        request.verify();
        return snapshot;
    }

    private static Snapshot parseSnapshot(OAuthLogin.Credential credential, ProviderRead usageRead,
                                           ProviderRead detailRead, ProviderRead subscriptionRead,
                                           Map<String, Object> official, Map<String, Object> legacy,
                                           long readAt, long planCheckedAt) {
        Map<String, Object> usage = usageRead.fields(), detail = detailRead.fields(), subscription = subscriptionRead.fields();
        Map<String, Object> limit = map(usage.get("rate_limit"));
        Map<String, Object> primary = map(limit.get("primary_window"));
        Map<String, Object> secondary = map(limit.get("secondary_window"));
        String billingPlan = safePlan(string(subscription, "plan_type"));
        Long billingExpiry = date(string(subscription, "active_until"));
        Map<String, Object> selectedOfficial = exactOfficial(official, credential.accountId);
        Map<String, Object> selectedLegacy = exactLegacy(legacy, credential.accountId);
        Workspace workspace = currentWorkspace(credential, selectedOfficial, selectedLegacy);
        String usagePlan = safePlan(string(usage, "plan_type"));
        String workspacePlan = Boolean.TRUE.equals(workspace.deactivated()) ? "" : workspace.plan();
        String authorizedPlan = authorizationPlan(credential);
        boolean fromAuthorization = usagePlan.isEmpty() && workspacePlan.isEmpty() && !authorizedPlan.isEmpty();
        String plan = firstText(usagePlan, workspacePlan, authorizedPlan, billingPlan);
        boolean businessContext = businessContext(usagePlan, workspacePlan, authorizedPlan, billingPlan);
        if (businessContext && plan.equals("premium")) plan = "business_premium";
        if (businessContext && billingPlan.equals("premium")) billingPlan = "business_premium";
        boolean matchedSubscription = compatibleSubscription(plan, billingPlan);
        Long subscriptionStart = matchedSubscription ? date(string(subscription, "active_start")) : null;
        Long subscriptionExpiry = matchedSubscription ? billingExpiry : null;
        if (subscriptionStart != null && subscriptionExpiry != null && subscriptionStart > subscriptionExpiry) subscriptionStart = null;
        Map<String, Object> entitlement = map(selectedLegacy.get("entitlement"));
        Long workspaceExpiry = isWorkspacePlan(plan) || workspace.kind().equals("workspace")
                ? date(string(entitlement, "expires_at")) : null;
        Billing billing = billing(matchedSubscription ? subscription : Collections.emptyMap(),
                entitlement, map(selectedLegacy.get("last_active_subscription")), planCheckedAt);
        Map<String, Object> summary = map(usage.get("rate_limit_reset_credits"));
        Long detailCount = count(detail.get("available_count"));
        Long summaryCount = count(summary.get("available_count"));
        Long applicable = count(detail.get("applicable_available_count"));
        if (applicable == null) applicable = count(summary.get("applicable_available_count"));
        Object rawCards = detail.get("credits");
        List<Credit> credits = parseCredits(rawCards);
        // A present but malformed/unsupported list must not turn into a count-only redemption.
        boolean credible = detailCount == null ? summaryCount != null : rawCards == null
                || rawCards instanceof List<?> rows && (rows.isEmpty() || !credits.isEmpty());
        ReadState state = usageRead.state()==ReadState.REAUTHENTICATE
                ? ReadState.REAUTHENTICATE
                : usageRead.state()==ReadState.READY || detailRead.state()==ReadState.READY
                  || subscriptionRead.state()==ReadState.READY || workspaceExpiry!=null || billing!=null
                  || !selectedOfficial.isEmpty() || !workspace.name().isEmpty()
                ? ReadState.READY : ReadState.UNAVAILABLE;
        return new Snapshot(plan, fromAuthorization && !plan.isEmpty(), subscriptionStart, subscriptionExpiry, workspaceExpiry,
                windowFor(primary, secondary, FIVE_HOURS), windowFor(primary, secondary, SEVEN_DAYS),
                detailCount != null ? detailCount : summaryCount, applicable, credits, credible, readAt, state,
                workspace, billing, usageMetadata(usage));
    }

    public static Snapshot readResetEligibility(OAuthLogin.Credential credential, Request request) {
        requireOpenAi(credential);
        ProviderRead usage = readOptional("/wham/usage", credential, request, AccountDashboard::send);
        checkOwner(usage.fields(), credential);
        ProviderRead detail = usage.state() == ReadState.REAUTHENTICATE ? UNAVAILABLE
                : readOwned("/wham/rate-limit-reset-credits", credential, request, AccountDashboard::send);
        request.verify();
        long now = System.currentTimeMillis();
        return parseSnapshot(credential, usage, detail, UNAVAILABLE, Collections.emptyMap(), Collections.emptyMap(), now, now);
    }

    private static boolean knownPersonalPlan(String plan) {
        return switch (plan) {
            case "free", "go", "plus", "pro", "prolite", "promax" -> true;
            default -> false;
        };
    }

    public static MembersPage readMembers(OAuthLogin.Credential credential, Request request, int offset) {
        return readMembers(credential, request, offset, AccountDashboard::send);
    }

    static MembersPage readMembers(OAuthLogin.Credential credential, Request request, int offset,
                                   Transport transport) {
        requireOpenAi(credential);
        if (offset < 0 || offset > 1000000 || offset % MEMBER_PAGE_SIZE != 0)
            throw new IllegalArgumentException("成员列表页码无效。");
        DetailRead result = readDetail(membersPath(credential.accountId, offset, MEMBER_PAGE_SIZE, ""),
                credential, request, transport);
        if (result.state() != DetailState.READY)
            return new MembersPage(result.state(), Collections.emptyList(), null, offset, MEMBER_PAGE_SIZE);
        Map<String, Object> fields = result.fields();
        Object reportedOffset = fields.get("offset");
        if (!(fields.get("items") instanceof List<?> rows) || rows.size() > MEMBER_PAGE_SIZE
                || (reportedOffset != null && !Long.valueOf(offset).equals(reportedOffset))) {
            return new MembersPage(DetailState.UNAVAILABLE, Collections.emptyList(), null, offset, MEMBER_PAGE_SIZE);
        }
        List<Member> members = new ArrayList<>();
        for (Object item : rows) {
            Map<String, Object> row = map(item);
            if (!rowInCurrentWorkspace(credential, row))
                return new MembersPage(DetailState.UNAVAILABLE, Collections.emptyList(), null, offset, MEMBER_PAGE_SIZE);
            if (!row.isEmpty()) {
                Member member = member(row, matchesOwnMember(credential, row));
                if (!member.id().isEmpty() || !member.name().isEmpty() || !member.email().isEmpty()) members.add(member);
            }
        }
        return new MembersPage(DetailState.READY, members, count(fields.get("total")), offset, MEMBER_PAGE_SIZE);
    }

    public static InvoicesPage readInvoices(OAuthLogin.Credential credential, Request request, Workspace current) {
        return readInvoices(credential, request, current, AccountDashboard::send);
    }

    static InvoicesPage readInvoices(OAuthLogin.Credential credential, Request request, Workspace current,
                                     Transport transport) {
        requireOpenAi(credential);
        request.verify();
        if (current == null || !credential.accountId.equals(current.id()) || !"owner".equals(current.role())
                || Boolean.TRUE.equals(current.deactivated()) || Boolean.FALSE.equals(current.canAccessWithSession())) {
            return new InvoicesPage(DetailState.OWNER_REQUIRED, Collections.emptyList());
        }
        String query = OAuthLogin.form(object("limit", INVOICE_LIMIT, "account_id", credential.accountId));
        DetailRead result = readDetail("/invoices?" + query, credential, request, transport);
        if (result.state() != DetailState.READY)
            return new InvoicesPage(result.state(), Collections.emptyList());
        if (!(result.fields().get("data") instanceof List<?> rows) || rows.size() > INVOICE_LIMIT)
            return new InvoicesPage(DetailState.UNAVAILABLE, Collections.emptyList());
        List<Invoice> invoices = new ArrayList<>();
        for (Object item : rows) {
            Map<String, Object> row = map(item);
            if (string(row, "object").equals("invoice")
                    && !differentIdentity(row, "account_id", credential.accountId)) {
                Invoice invoice = invoice(row);
                if (invoice != null) invoices.add(invoice);
            }
        }
        return new InvoicesPage(DetailState.READY, invoices);
    }

    private static Member readOwnMember(OAuthLogin.Credential credential, Request request, Transport transport) {
        // The explicit query is scoped to the grant's own email. No automatic roster paging.
        DetailRead response = readDetail(membersPath(credential.accountId, 0, OWN_MEMBER_LIMIT,
                credential.email.trim()), credential, request, transport);
        if (response.state() != DetailState.READY || !(response.fields().get("items") instanceof List<?> rows)
                || rows.size() > OWN_MEMBER_LIMIT) return null;
        Member found = null;
        for (Object item : rows) {
            Map<String, Object> row = map(item);
            if (!couldBeOwnMember(credential, row)) continue;
            if (found != null || !matchesOwnMember(credential, row)) return null;
            found = member(row, true);
        }
        return found;
    }

    private static Snapshot withCurrentMember(Snapshot snapshot, Member member) {
        Workspace current = snapshot.selectedWorkspace();
        Workspace updated = new Workspace(current.id(), current.name(), current.kind(), current.plan(),
                current.deactivated(), current.canAccessWithSession(), firstText(member.role(), current.role()),
                firstText(member.seat(), current.seat()));
        return new Snapshot(snapshot.plan(), snapshot.planFromAuthorization(), snapshot.subscriptionStartsAt(),
                snapshot.subscriptionExpiresAt(), snapshot.workspaceEntitlementExpiresAt(), snapshot.fiveHours(),
                snapshot.sevenDays(), snapshot.availableCredits(), snapshot.applicableCredits(), snapshot.credits(),
                snapshot.creditsRead(), snapshot.readAt(), snapshot.readState(), updated, snapshot.billing(),
                snapshot.usageMetadata());
    }

    private static String membersPath(String accountId, int offset, int limit, String query) {
        if (!ManagedOpenAi.accountIdValue(accountId) || accountId.equalsIgnoreCase("default"))
            throw new IllegalArgumentException("工作空间标识无效。");
        return "/accounts/" + accountId + "/users?" + OAuthLogin.form(object("offset", offset, "limit", limit, "query", query));
    }

    private static DetailRead readDetail(String path, OAuthLogin.Credential credential, Request request,
                                         Transport transport) {
        request.verify();
        try {
            Object decoded = decode(transport.send(path, null, credential, request));
            request.verify();
            if (decoded instanceof Map<?, ?>) {
                Map<String, Object> fields = map(decoded);
                checkOwner(fields, credential);
                return new DetailRead(DetailState.READY, fields);
            }
        } catch (AuthorizationRequired | PermissionDenied ignored) {
            request.verify();
            return new DetailRead(DetailState.DENIED, Collections.emptyMap());
        } catch (IOException | IllegalArgumentException ignored) {
            request.verify();
        }
        return new DetailRead(DetailState.UNAVAILABLE, Collections.emptyMap());
    }

    private static Member member(Map<String, Object> row, boolean self) {
        return new Member(cleanText(row, "id", 160), cleanText(row, "name", 100), cleanText(row, "email", 254),
                role(cleanText(row, "role", 48)), seat(cleanText(row, "seat_type", 32)),
                date(string(row, "created_time")), date(string(row, "deactivated_time")), self);
    }

    private static boolean emailKey(String value) {
        String email = value.trim();
        return email.length() <= 254 && email.matches("[^\\s@]+@[^\\s@]+") && email.chars().noneMatch(Character::isISOControl);
    }

    private static boolean couldBeOwnMember(OAuthLogin.Credential credential, Map<String, Object> row) {
        if (!credential.email.isEmpty() && credential.email.trim().equalsIgnoreCase(cleanText(row, "email", 254))) return true;
        if (credential.userId.isEmpty()) return false;
        return credential.userId.equals(row.get("id"))
                || ownCompoundMemberId(credential, row.get("account_user_id"));
    }

    private static boolean matchesOwnMember(OAuthLogin.Credential credential, Map<String, Object> row) {
        if (!rowInCurrentWorkspace(credential, row)) return false;
        String email = cleanText(row, "email", 254);
        Object memberId = row.get("id"), compound = row.get("account_user_id");
        boolean sameEmail = !email.isEmpty() && email.equalsIgnoreCase(credential.email.trim());
        if (!credential.email.isEmpty() && !email.isEmpty() && !sameEmail) return false;
        if (memberId != null && (credential.userId.isEmpty() || !credential.userId.equals(memberId))) return false;
        if (compound != null && !ownCompoundMemberId(credential, compound)) return false;
        return memberId != null || compound != null || sameEmail;
    }

    private static boolean rowInCurrentWorkspace(OAuthLogin.Credential credential, Map<String, Object> row) {
        if (differentIdentity(row, "account_id", credential.accountId)) return false;
        Object rawCompound = row.get("account_user_id");
        if (rawCompound == null) return true;
        if (!(rawCompound instanceof String compound) || compound.isEmpty() || compound.length() > 300) return false;
        int suffix = compound.lastIndexOf("__");
        if (suffix < 0) return true;
        return suffix > 0 && credential.accountId.equals(compound.substring(suffix + 2))
                && (!row.containsKey("id") || row.get("id") == null || compound.substring(0, suffix).equals(row.get("id")));
    }

    private static Invoice invoice(Map<String, Object> row) {
        String status = switch (string(row, "status")) {
            case "draft", "open", "paid", "uncollectible", "void" -> string(row, "status");
            default -> "";
        };
        boolean paid = status.equals("paid");
        String currency = cleanText(row, "currency", 3).toUpperCase(Locale.ROOT);
        if (!currency.matches("[A-Z]{3}")) currency = "";
        String amount = invoiceAmount(count(row.get(paid ? "amount_paid" : "amount_due")), currency);
        Long created = epochMillis(row.get("created"));
        return status.isEmpty() && amount.isEmpty() && created == null ? null : new Invoice(status, currency, amount, paid, created);
    }

    private static String invoiceAmount(Long minor, String currency) {
        if (minor == null || currency.isEmpty()) return "";
        try {
            int fractionDigits = switch (currency) {
                // Stripe represents these backward-compatible charge amounts with two decimal places.
                case "ISK", "UGX" -> 2;
                case "BIF", "CLP", "DJF", "GNF", "JPY", "KMF", "KRW", "MGA", "PYG", "RWF",
                        "VND", "VUV", "XAF", "XOF", "XPF" -> 0;
                default -> Currency.getInstance(currency).getDefaultFractionDigits();
            };
            return fractionDigits < 0 ? "" : BigDecimal.valueOf(minor, fractionDigits).toPlainString();
        } catch (IllegalArgumentException ignored) {
            return "";
        }
    }

    private static Map<String, Object> exactOfficial(Map<String, Object> fields, String accountId) {
        Object rows = fields.get("accounts");
        Map<String, Object> selected = Collections.emptyMap();
        if (rows instanceof List<?> list && list.size() <= MAX_WORKSPACES) {
            for (Object item : list) {
                Map<String, Object> row = map(item);
                if (!accountId.equals(row.get("id"))) continue;
                if (!selected.isEmpty() || !exactRow(row, accountId)) return Collections.emptyMap();
                selected = row;
            }
        } else if (rows instanceof Map<?, ?>) {
            Map<String, Object> row = exactLegacy(fields, accountId);
            if (accountId.equals(map(row.get("account")).get("account_id"))) selected = row;
        }
        return selected;
    }

    private static boolean exactRow(Map<String, Object> row, String id) {
        Object rawAccount = row.get("account");
        Map<String, Object> account = map(rawAccount);
        return (rawAccount == null || rawAccount instanceof Map<?, ?>) && !differentIdentity(row, "id", id)
                && !differentIdentity(row, "account_id", id) && !differentIdentity(account, "account_id", id);
    }

    private static Workspace currentWorkspace(OAuthLogin.Credential credential, Map<String, Object> official,
                                               Map<String, Object> legacy) {
        Map<String, Object> officialAccount = map(official.get("account")), legacyAccount = map(legacy.get("account"));
        String kind = firstText(workspaceText(official, officialAccount, "structure", 24),
                workspaceText(legacy, legacyAccount, "structure", 24));
        if (!kind.equals("personal") && !kind.equals("workspace")) {
            String authorized = authorizationPlan(credential);
            kind = isWorkspacePlan(authorized) ? "workspace" : knownPersonalPlan(authorized) ? "personal" : "";
        }
        String plan = firstText(safePlan(workspaceText(official, officialAccount, "plan_type", 48)),
                safePlan(workspaceText(legacy, legacyAccount, "plan_type", 48)));
        String name = firstText(workspaceText(official, officialAccount, "name", 100),
                workspaceText(legacy, legacyAccount, "name", 100));
        Boolean deactivated = firstValue(flag(official, "is_deactivated"), firstValue(flag(officialAccount, "is_deactivated"),
                firstValue(flag(legacy, "is_deactivated"), flag(legacyAccount, "is_deactivated"))));
        Boolean canAccess = firstValue(flag(official, "can_access_with_session"), flag(legacy, "can_access_with_session"));
        String role = firstText(memberRole(credential, official, officialAccount), memberRole(credential, legacy, legacyAccount));
        String seat = firstText(memberSeat(credential, official, officialAccount), memberSeat(credential, legacy, legacyAccount));
        return new Workspace(credential.accountId, name, kind, plan, deactivated, canAccess, role, seat);
    }

    private static String workspaceText(Map<String, Object> row, Map<String, Object> account, String key, int limit) {
        return firstText(cleanText(row, key, limit), cleanText(account, key, limit));
    }

    private static String memberRole(OAuthLogin.Credential credential, Map<String, Object> row, Map<String, Object> account) {
        return memberMatches(credential, row, account) ? role(firstText(cleanText(account, "account_user_role", 48),
                cleanText(row, "account_user_role", 48), cleanText(account, "role", 48))) : "";
    }

    private static String memberSeat(OAuthLogin.Credential credential, Map<String, Object> row, Map<String, Object> account) {
        return memberMatches(credential, row, account) ? seat(firstText(cleanText(account, "seat_type", 32),
                cleanText(row, "seat_type", 32))) : "";
    }

    private static boolean memberMatches(OAuthLogin.Credential credential, Map<String, Object> row,
                                         Map<String, Object> account) {
        if (credential.userId.isEmpty()) return false;
        return memberIdMatches(credential, row) && memberIdMatches(credential, account);
    }

    private static boolean memberIdMatches(OAuthLogin.Credential credential, Map<String, Object> fields) {
        if (differentIdentity(fields, "user_id", credential.userId)
                || differentIdentity(fields, "chatgpt_user_id", credential.userId)) return false;
        Object memberId = fields.get("account_user_id");
        return memberId == null || ownCompoundMemberId(credential, memberId);
    }

    private static boolean ownCompoundMemberId(OAuthLogin.Credential credential, Object memberId) {
        if (credential.userId.isEmpty() || !(memberId instanceof String)) return false;
        Map<String, Object> access = ManagedOpenAi.accountClaims(OAuthLogin.claims(credential.access));
        String claimedId = string(access, "chatgpt_account_user_id");
        if (!credential.accountId.equals(string(access, "chatgpt_account_id"))
                || !credential.userId.equals(string(access, "chatgpt_user_id"))) claimedId = "";
        return memberId.equals(credential.userId + "__" + credential.accountId)
                || (!claimedId.isEmpty() && claimedId.equals(memberId));
    }

    private static boolean differentIdentity(Map<String, Object> fields, String name, String expected) {
        return fields.containsKey(name) && !expected.equals(fields.get(name));
    }

    private static Map<String, Object> exactLegacy(Map<String, Object> fields, String accountId) {
        if (!ManagedOpenAi.accountIdValue(accountId) || accountId.equalsIgnoreCase("default")) return Collections.emptyMap();
        Map<String, Object> row = map(map(fields.get("accounts")).get(accountId));
        return exactRow(row, accountId) ? row : Collections.emptyMap();
    }

    private static String role(String raw) {
        return switch (normalizedPlan(raw)) {
            case "account_owner", "owner" -> "owner";
            case "account_admin", "admin" -> "admin";
            case "account_member", "member", "standard_user" -> "member";
            case "account_analytics_viewer", "analytics_viewer" -> "analytics_viewer";
            default -> "";
        };
    }

    private static String seat(String raw) {
        return switch (normalizedPlan(raw)) {
            case "standard" -> "standard";
            case "premium", "prolite" -> "premium";
            case "default" -> "default";
            case "usage_based" -> "usage_based";
            default -> "";
        };
    }

    private static Billing billing(Map<String, Object> subscription, Map<String, Object> entitlement,
                                   Map<String, Object> lastSubscription, long now) {
        Boolean active = firstValue(flag(subscription, "is_active"), flag(entitlement, "has_active_subscription"));
        Boolean delinquent = firstValue(flag(subscription, "is_delinquent"), flag(entitlement, "is_delinquent"));
        String subscriptionId = cleanText(entitlement, "subscription_id", 128);
        String lastId = cleanText(lastSubscription, "subscription_id", 128);
        boolean lastMatches = subscriptionId.isEmpty() || lastId.isEmpty() || subscriptionId.equals(lastId);
        Boolean legacyRenewal = lastMatches && Boolean.TRUE.equals(flag(entitlement, "has_active_subscription"))
                ? flag(lastSubscription, "will_renew") : null;
        Boolean willRenew = firstValue(flag(subscription, "will_renew"), legacyRenewal);
        String cadence = switch (normalizedPlan(cleanText(subscription, "billing_period", 24))) {
            case "monthly", "month" -> "monthly";
            case "annual", "annually", "yearly", "year" -> "annual";
            default -> "";
        };
        String currency = cleanText(subscription, "billing_currency", 3).toUpperCase(Locale.ROOT);
        if (!currency.matches("[A-Z]{3}")) currency = "";
        Long cancelsAt = date(string(entitlement, "cancels_at"));
        Long renewsAt = date(string(entitlement, "renews_at"));
        if (!Boolean.TRUE.equals(flag(entitlement, "has_active_subscription"))
                || !Boolean.FALSE.equals(flag(entitlement, "is_delinquent"))
                || !Boolean.TRUE.equals(legacyRenewal) || Boolean.FALSE.equals(willRenew)
                || Boolean.TRUE.equals(delinquent) || Boolean.FALSE.equals(active)
                || !entitlement.containsKey("cancels_at") || entitlement.get("cancels_at") != null
                || renewsAt != null && renewsAt <= now) renewsAt = null;
        Long graceEndsAt = date(string(subscription, "grace_period_end_timestamp"));
        Long delinquentSince = date(string(subscription, "became_delinquent_timestamp"));
        if (graceEndsAt != null && delinquentSince != null && graceEndsAt < delinquentSince) graceEndsAt = null;
        String purchasePlatform = cleanText(subscription, "purchase_origin_platform", 48);
        if (purchasePlatform.isEmpty() && lastMatches && Boolean.TRUE.equals(active)) {
            purchasePlatform = cleanText(lastSubscription, "purchase_origin_platform", 48);
        }
        if (purchasePlatform.equals("chatgpt_not_purchased")) purchasePlatform = "";
        if (active == null && willRenew == null && delinquent == null && cadence.isEmpty() && currency.isEmpty()
                && renewsAt == null && cancelsAt == null && graceEndsAt == null && delinquentSince == null
                && purchasePlatform.isEmpty()) return null;
        return new Billing(active, willRenew, delinquent, cadence, currency, renewsAt, cancelsAt, graceEndsAt,
                delinquentSince, purchasePlatform);
    }

    private static UsageMetadata usageMetadata(Map<String, Object> usage) {
        Map<String, Object> rawCredits = map(usage.get("credits"));
        Boolean hasCredits = flag(rawCredits, "has_credits"), unlimited = flag(rawCredits, "unlimited");
        String balance = quantity(rawCredits, "balance");
        CodexCredits credits = hasCredits != null || unlimited != null || !balance.isEmpty()
                ? new CodexCredits(hasCredits, unlimited, balance) : null;
        Map<String, Object> control = map(usage.get("spend_control"));
        Map<String, Object> individual = map(control.get("individual_limit"));
        Boolean reached = flag(control, "reached");
        SpendControl spend = readSpendControl(individual, reached);
        String restriction = cleanText(map(usage.get("rate_limit_reached_type")), "type", 64);
        if (!restriction.matches("[a-z0-9_]{1,64}")) restriction = "";
        Map<String, Object> rateLimit = map(usage.get("rate_limit"));
        Boolean allowed = flag(rateLimit, "allowed"), limitReached = flag(rateLimit, "limit_reached");
        Boolean ordinaryAllowed = flag(usage, "ordinary_usage_allowed");
        List<AdditionalLimit> limits = new ArrayList<>();
        if (usage.get("additional_rate_limits") instanceof List<?> rows && rows.size() <= 32) {
            for (Object item : rows) {
                Map<String, Object> row = map(item);
                String name = cleanText(row, "limit_name", 100);
                String feature = cleanText(row, "metered_feature", 100);
                Map<String, Object> rate = map(row.get("rate_limit"));
                Window primary = parseWindow(map(rate.get("primary_window")));
                Window secondary = parseWindow(map(rate.get("secondary_window")));
                if ((!name.isEmpty() || !feature.isEmpty()) && (primary != null || secondary != null))
                    limits.add(new AdditionalLimit(name, feature, primary, secondary));
            }
        }
        return credits == null && spend == null && restriction.isEmpty() && limits.isEmpty()
                && allowed == null && limitReached == null && ordinaryAllowed == null
                ? null : new UsageMetadata(credits, spend, restriction, limits, allowed, limitReached, ordinaryAllowed);
    }

    private static SpendControl readSpendControl(Map<String, Object> individual, Boolean reached) {
        Long remainingPercent = count(individual.get("remaining_percent"));
        if (remainingPercent != null && remainingPercent > 100) remainingPercent = null;
        String limit = quantity(individual, "limit"), used = quantity(individual, "used");
        String remaining = quantity(individual, "remaining"), unit = cleanText(individual, "unit", 24);
        Long resetAt = epochMillis(individual.get("reset_at"));
        if (reached == null && limit.isEmpty() && used.isEmpty() && remaining.isEmpty()
                && remainingPercent == null && resetAt == null) return null;
        return new SpendControl(reached, limit, used, remaining, unit, remainingPercent, resetAt);
    }

    private static String quantity(Map<String, Object> fields, String key) {
        String value = string(fields, key);
        return value.length() <= 44 && value.matches("(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?") ? value : "";
    }

    private static String cleanText(Map<String, Object> fields, String key, int maximum) {
        String value = string(fields, key);
        if (value.length() > maximum || value.chars().anyMatch(c -> Character.isISOControl(c)
                || Character.getType(c) == Character.FORMAT)) return "";
        return value.trim();
    }

    private static Boolean flag(Map<String, Object> fields, String key) {
        return fields.get(key) instanceof Boolean result ? result : null;
    }

    private static <T> T firstValue(T primary, T fallback) { return primary != null ? primary : fallback; }

    private static String firstText(String... values) {
        for (String value : values) if (!value.isEmpty()) return value;
        return "";
    }

    public static Redemption redeem(OAuthLogin.Credential credential, String intentId, String creditId, Request request) throws IOException {
        requireOpenAi(credential);
        return redeem(credential, intentId, creditId, request, AccountDashboard::send);
    }

    static Redemption redeem(OAuthLogin.Credential credential, String intentId, String creditId,
                              Request request, Transport transport) throws IOException {
        Map<String, Object> body = object("redeem_request_id", intentId);
        if (creditId != null) body.put("credit_id", creditId);
        request.verify();
        Map<String, Object> result = map(decode(transport.send("/wham/rate-limit-reset-credits/consume",
                encode(body), credential, request)));
        request.verify();
        checkOwner(result, credential);
        return switch (string(result, "code")) {
            case "reset" -> Redemption.RESET;
            case "nothing_to_reset" -> Redemption.NOTHING_TO_RESET;
            case "no_credit" -> Redemption.NO_CREDIT;
            case "already_redeemed" -> Redemption.ALREADY_REDEEMED;
            default -> throw new IOException("未能确认重置结果。");
        };
    }

    private static ProviderRead readOptional(String path, OAuthLogin.Credential credential,
                                                     Request request, Transport transport) {
        request.verify();
        try {
            Object decoded = decode(transport.send(path, null, credential, request));
            if (decoded instanceof Map<?, ?>) return new ProviderRead(map(decoded),ReadState.READY);
        } catch (AuthorizationRequired e) { return new ProviderRead(Collections.emptyMap(),ReadState.REAUTHENTICATE); }
        catch (IOException | IllegalArgumentException e) { /* The other independent reads can still succeed. */ }
        return UNAVAILABLE;
    }

    private static ProviderRead readOwned(String path, OAuthLogin.Credential credential,
                                          Request request, Transport transport) {
        ProviderRead response = readOptional(path, credential, request, transport);
        try { checkOwner(response.fields(), credential); }
        catch (IllegalArgumentException ignored) { return UNAVAILABLE; }
        return response;
    }

    private static String send(String path, String body, OAuthLogin.Credential credential, Request request) throws IOException {
        request.verify();
        var connection = (HttpsURLConnection) URI.create(BACKEND + path).toURL().openConnection();
        connection.setRequestMethod(body == null ? "GET" : "POST");
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(10000);
        connection.setRequestProperty("Accept", "application/json");
        connection.setRequestProperty("Cache-Control", "no-store");
        connection.setRequestProperty("Authorization", "Bearer " + credential.access);
        connection.setRequestProperty("ChatGPT-Account-Id", credential.accountId);
        request.attach(connection);
        try {
            request.verify();
            if (body != null) {
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(bytes.length);
                connection.setRequestProperty("Content-Type", "application/json");
                try (OutputStream output = connection.getOutputStream()) {
                    request.verify();
                    output.write(bytes);
                }
            }
            int status = connection.getResponseCode();
            if (status == 401) throw new AuthorizationRequired();
            if (status == 403) throw new PermissionDenied();
            if (status != 200) throw new IOException("官方服务未返回账号信息。");
            try (InputStream input = connection.getInputStream(); ByteArrayOutputStream data = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[4096];
                long start = System.nanoTime();
                int bytes;
                while ((bytes = input.read(buffer)) != -1) {
                    request.verify();
                    if (bytes > MAX_RESPONSE_BYTES - data.size() || System.nanoTime() - start > 10000000000L)
                        throw new IOException("官方响应过大或超时。");
                    data.write(buffer, 0, bytes);
                }
                return data.toString(StandardCharsets.UTF_8.name());
            }
        } finally {
            request.detach(connection);
            connection.disconnect();
        }
    }

    private static void requireOpenAi(OAuthLogin.Credential credential) {
        if (credential == null || !headerValue(credential.access, 131072)
                || !headerValue(credential.accountId, 512)) throw new IllegalArgumentException("此登录无法读取 Codex 账号信息。");
    }

    private static boolean headerValue(String value, int max) {
        return value.length() > 0 && value.length() <= max && value.chars().allMatch(c -> c > 32 && c < 127);
    }

    private static void checkOwner(Map<String, Object> fields, OAuthLogin.Credential credential) {
        Object account = fields.get("account_id"), user = fields.get("user_id"), rawEmail = fields.get("email");
        String email = string(fields, "email").trim();
        boolean missingPhoneEmail = !credential.verifiedPhone.isEmpty() && credential.email.isEmpty();
        boolean knownOwner = credential.accountId.equals(account) && !credential.userId.isEmpty() && credential.userId.equals(user);
        boolean compatibleEmail = !email.isEmpty() && (credential.email.trim().equalsIgnoreCase(email) || missingPhoneEmail && knownOwner);
        if ((account != null && !credential.accountId.equals(account))
                || (user != null && (!(user instanceof String id) || id.trim().isEmpty()
                    || (!credential.userId.isEmpty() && !credential.userId.equals(id))))
                || (rawEmail != null && !compatibleEmail)) {
            throw new IllegalArgumentException("官方数据与本次登录账号不一致。");
        }
    }

    private static String safePlan(String value) {
        String plan = normalizedPlan(value);
        if (!plan.matches("[a-z0-9_]{1,48}") || plan.equals("unknown")) return "";
        return switch (plan) {
            case "chatgptfreeplan" -> "free";
            case "chatgptplusplan" -> "plus";
            case "chatgptproplan" -> "pro";
            case "chatgptteamplan" -> "team";
            case "chatgptbusinessplan" -> "business";
            case "businesspremium", "business_premium", "self_serve_business_prolite",
                    "chatgptbusinesspremiumplan", "chatgptbusinesspremium" -> "business_premium";
            case "chatgptenterpriseplan" -> "enterprise";
            case "chatgpteduplan" -> "edu";
            default -> plan;
        };
    }

    private static boolean businessContext(String... plans) {
        for (String plan : plans) if (!plan.isEmpty() && !plan.equals("premium")) return businessFamily(plan);
        return false;
    }

    private static boolean compatibleSubscription(String plan, String subscription) {
        if (plan.equals("free") || subscription.equals("free")) return false;
        return plan.isEmpty() || subscription.isEmpty() || plan.equals(subscription)
                || businessFamily(plan) && businessFamily(subscription) && (genericBusiness(plan) || genericBusiness(subscription));
    }

    private static boolean genericBusiness(String plan) { return plan.equals("business") || plan.equals("team"); }

    public static String authorizationPlan(OAuthLogin.Credential credential) {
        if (credential == null) return "";
        Map<String, Object> access = ManagedOpenAi.accountClaims(OAuthLogin.claims(credential.access));
        String accessAccount = string(access, "chatgpt_account_id");
        String accessUser = string(access, "chatgpt_user_id");
        if ((!accessAccount.isEmpty() && !accessAccount.equals(credential.accountId))
                || (!accessUser.isEmpty() && !credential.userId.isEmpty() && !accessUser.equals(credential.userId))) return "";
        if (accessAccount.equals(credential.accountId)) {
            String plan = safePlan(string(access, "chatgpt_plan_type"));
            if (!plan.isEmpty()) return plan;
        }
        // The initial grant can carry the same selected workspace in the ID token only.
        // A retained ID token from an earlier workspace after a switch cannot supply its plan.
        Map<String, Object> id = ManagedOpenAi.accountClaims(OAuthLogin.claims(credential.idToken));
        String idUser = string(id, "chatgpt_user_id");
        return credential.accountId.equals(string(id, "chatgpt_account_id"))
                && (idUser.isEmpty() || credential.userId.isEmpty() || idUser.equals(credential.userId))
                ? safePlan(string(id, "chatgpt_plan_type")) : "";
    }

    private static boolean businessFamily(String plan) {
        return switch (safePlan(plan)) {
            case "team", "business", "business_standard", "business_premium", "self_serve_business_usage_based" -> true;
            default -> false;
        };
    }

    public static boolean isWorkspacePlan(String plan) {
        if (businessFamily(plan)) return true;
        return switch (safePlan(plan)) {
            case "enterprise", "ent26", "enterprise_cbp_automation", "enterprise_cbp_usage_based", "hc",
                    "edu", "education", "edu_plus", "edu_pro", "sci", "sci_plus" -> true;
            default -> false;
        };
    }

    private static String normalizedPlan(String plan) {
        return plan.trim().toLowerCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
    }

    private static Window windowFor(Map<String, Object> first, Map<String, Object> second, long duration) {
        Long firstLength = count(first.get("limit_window_seconds"));
        Map<String, Object> selected = firstLength != null && firstLength == duration ? first : second;
        Long seconds = count(selected.get("limit_window_seconds"));
        return seconds == null || seconds != duration ? null : parseWindow(selected);
    }

    private static Window parseWindow(Map<String, Object> selected) {
        Double remaining = null;
        if (selected.get("used_percent") instanceof Number used) {
            double percent = used.doubleValue();
            if (Double.isFinite(percent) && percent >= 0 && percent <= 100) remaining = 100.0 - percent;
        }
        Long resetAt = epochMillis(selected.get("reset_at"));
        return remaining == null && resetAt == null ? null : new Window(remaining, resetAt);
    }

    private static Long epochMillis(Object value) {
        Long epoch = count(value);
        return epoch != null && epoch > 0 && epoch <= MAX_DATE / 1000 ? epoch * 1000 : null;
    }

    private static List<Credit> parseCredits(Object value) {
        if (!(value instanceof List<?> items)) return Collections.emptyList();
        List<Credit> result = new ArrayList<>();
        for (Object item : items) {
            Map<String, Object> fields = map(item);
            String id = string(fields, "id");
            if (!headerValue(id, 512) || !"codex_rate_limits".equals(string(fields, "reset_type"))
                    || !"available".equals(string(fields, "status"))) continue;
            Long expiry = date(string(fields, "expires_at"));
            if (fields.get("expires_at") == null || expiry != null) result.add(new Credit(id, expiry));
        }
        return result;
    }

    private static Long count(Object value) {
        return value instanceof Long number && number >= 0L ? number : null;
    }

    private static Long date(String value) {
        if (value.isEmpty() || value.length() > 64) return null;
        try {
            long milliseconds = OffsetDateTime.parse(value).toInstant().toEpochMilli();
            return milliseconds > 0 && milliseconds <= MAX_DATE ? milliseconds : null;
        } catch (DateTimeException | ArithmeticException e) { return null; }
    }
}
