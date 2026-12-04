using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Threading;
using System.Web.Script.Serialization;

namespace AccountSplit2FA
{
    public enum LoginProvider { OpenAI }

    // OpenAI OAuth protocol values used by the Codex client.
    public sealed class OAuthLogin
    {
        internal const string OpenAiClientId = "app_EMoamEEZ73f0CkXaXp7hrann";
        private const string OpenAiTokenEndpoint = "https://auth.openai.com/oauth/token";
        public readonly LoginProvider Provider;
        public readonly string State, Verifier;
        public readonly DateTime Deadline;
        public readonly string ExpectedEmail, ExpectedPhone;
        private readonly bool includeLoginHint;
        private bool used;
        public OAuthLogin(LoginProvider provider, string account, bool includeLoginHint = true) {
            if (!Enum.IsDefined(typeof(LoginProvider), provider)) throw new ArgumentException("服务类型无效。");
            ExpectedPhone = NormalizePhone(account);
            ExpectedEmail = ExpectedPhone.Length == 0 ? (account ?? "").Trim() : "";
            this.includeLoginHint = includeLoginHint;
            Provider = provider; State = RandomText(); Verifier = RandomText(); Deadline = DateTime.UtcNow.AddMinutes(15);
        }
        public static bool IsPhoneAccount(string account) { return NormalizePhone(account).Length > 0; }
        internal static string NormalizePhone(string input)
        {
            string text = (input ?? "").Trim();
            if (text.Length < 3 || text.Length > 64 || text[0] != '+') return "";
            var digits = new StringBuilder(16);
            digits.Append('+');
            for (int i = 1; i < text.Length; i++) {
                char c = text[i];
                if (c >= '0' && c <= '9') digits.Append(c);
                else if (c != ' ' && c != '-' && c != '.' && c != '(' && c != ')' && c != '\u00A0' && c != '\u202F') return "";
            }
            return digits.Length >= 3 && digits.Length <= 16 && digits[1] != '0' ? digits.ToString() : "";
        }
        private static string RandomText() { byte[] b = new byte[32]; using (RandomNumberGenerator r = RandomNumberGenerator.Create()) r.GetBytes(b); return Base64Url(b); }
        internal static string Base64Url(byte[] b) { return Convert.ToBase64String(b).TrimEnd('=').Replace('+', '-').Replace('/', '_'); }
        public int Port { get { return 1455; } }
        public string Redirect { get { return "http://localhost:1455/auth/callback"; } }
        public string ClientId { get { return OpenAiClientId; } }
        public string TokenEndpoint { get { return OpenAiTokenEndpoint; } }
        public string AuthorizationUrl {
            get {
                string challenge; using (SHA256 sha = SHA256.Create()) challenge = Base64Url(sha.ComputeHash(Encoding.ASCII.GetBytes(Verifier)));
                Dictionary<string, object> p = new Dictionary<string, object> { {"client_id", ClientId}, {"response_type", "code"}, {"redirect_uri", Redirect}, {"state", State}, {"code_challenge", challenge}, {"code_challenge_method", "S256"} };
                p["scope"] = "openid email profile offline_access";
                p["prompt"] = "login";
                p["id_token_add_organizations"] = "true";
                p["codex_cli_simplified_flow"] = "true";
                if (includeLoginHint && ExpectedEmail.Length > 0) p["login_hint"] = ExpectedEmail;
                return "https://auth.openai.com/oauth/authorize?" + Form(p);
            }
        }
        private Dictionary<string, string> CallbackParameters(string text) {
            if (DateTime.UtcNow >= Deadline) throw new FormatException("登录已超时，请重新开始。");
            Uri uri, expected = new Uri(Redirect);
            if (text == null || text.Length > 16384 || !Uri.TryCreate(text.Trim(), UriKind.Absolute, out uri) || uri.Scheme != "http" || uri.Host != "localhost" || uri.Port != Port || uri.AbsolutePath != expected.AbsolutePath || uri.UserInfo.Length > 0 || uri.Fragment.Length > 0)
                throw new FormatException("请粘贴本次登录跳转的完整 localhost 回调地址。");
            Dictionary<string, string> p = Query(uri.Query);
            if (!p.ContainsKey("state") || !ConstantEquals(p["state"], State)) throw new FormatException("回调不属于本次登录，请重新授权。");
            return p;
        }
        public bool IsDenial(string text) { try { return CallbackParameters(text).ContainsKey("error"); } catch (FormatException) { return false; } }
        public string ValidateCallback(string text) {
            Dictionary<string, string> p = CallbackParameters(text);
            if (p.ContainsKey("error")) throw new FormatException("官方网页未授予授权，请重新开始登录。");
            string code; if (!p.TryGetValue("code", out code) || String.IsNullOrWhiteSpace(code) || code.Length > 8192) throw new FormatException("回调缺少授权码。");
            lock (this) if (used) throw new FormatException("本次授权码已处理，请重新登录。");
            return code;
        }
        public Dictionary<string, object> TakeExchange(string callback) {
            lock (this) {
                string code = ValidateCallback(callback); used = true;
                Dictionary<string, object> p = new Dictionary<string, object> { {"grant_type", "authorization_code"}, {"code", code}, {"redirect_uri", Redirect}, {"client_id", ClientId}, {"code_verifier", Verifier} };
                return p;
            }
        }
        internal static bool ConstantEquals(string a, string b) { if (a.Length != b.Length) return false; int diff = 0; for (int i = 0; i < a.Length; i++) diff |= a[i] ^ b[i]; return diff == 0; }
        internal static Dictionary<string, string> Query(string query) {
            Dictionary<string, string> p = new Dictionary<string, string>(StringComparer.Ordinal);
            foreach (string part in query.TrimStart('?').Split('&')) {
                if (part.Length == 0) continue; int eq = part.IndexOf('=');
                string key = Uri.UnescapeDataString((eq < 0 ? part : part.Substring(0, eq)).Replace('+', ' '));
                string value = Uri.UnescapeDataString((eq < 0 ? "" : part.Substring(eq + 1)).Replace('+', ' '));
                if (p.ContainsKey(key)) throw new FormatException("回调包含重复参数。"); p.Add(key, value);
            } return p;
        }
        internal static string Form(IDictionary<string, object> p) { List<string> parts = new List<string>(); foreach (KeyValuePair<string, object> e in p) parts.Add(Uri.EscapeDataString(e.Key) + "=" + Uri.EscapeDataString(Convert.ToString(e.Value, CultureInfo.InvariantCulture))); return String.Join("&", parts.ToArray()); }
        internal static JavaScriptSerializer Json() { return new JavaScriptSerializer { MaxJsonLength = 1048576, RecursionLimit = 32 }; }
        internal static string Str(IDictionary<string, object> p, string k) { object v; return p != null && p.TryGetValue(k, out v) && v is string ? (string)v : ""; }
        internal static Dictionary<string, object> Obj(IDictionary<string, object> p, string k) { object v; return p != null && p.TryGetValue(k, out v) ? v as Dictionary<string, object> : null; }
        internal static Dictionary<string, object> Claims(string token) {
            try { string[] parts = token.Split('.'); if (parts.Length != 3 || parts[1].Length > 131072) return null; string payload = parts[1].Replace('-', '+').Replace('_', '/'); payload = payload.PadRight((payload.Length + 3) / 4 * 4, '='); return Json().DeserializeObject(Encoding.UTF8.GetString(Convert.FromBase64String(payload))) as Dictionary<string, object>; }
            catch (Exception e) { if (!(e is FormatException || e is ArgumentException || e is InvalidOperationException)) throw; return null; }
        }
        public LoginCredential ParseTokens(string json, DateTime now) {
            Dictionary<string, object> p;
            try { p = Json().DeserializeObject(json) as Dictionary<string, object>; } catch (ArgumentException) { throw new FormatException("授权服务返回了无效数据。"); }
            if (p == null) throw new FormatException("授权服务返回了无效数据。");
            string access = Str(p, "access_token"), refresh = Str(p, "refresh_token"), id = Str(p, "id_token"); long seconds; object raw;
            if (String.IsNullOrWhiteSpace(access) || String.IsNullOrWhiteSpace(refresh) || !p.TryGetValue("expires_in", out raw) || !Int64.TryParse(Convert.ToString(raw, CultureInfo.InvariantCulture), out seconds) || seconds < 1 || seconds > 31536000)
                throw new FormatException("授权服务未返回完整、可刷新的凭据。");
            Dictionary<string, object> claims = Claims(id), accessClaims = Claims(access), idAuth = Obj(claims, "https://api.openai.com/auth"),
                accessAuth = Obj(accessClaims, "https://api.openai.com/auth"), auth = accessAuth ?? idAuth;
            string email = Str(claims, "email"), account = Str(auth, "chatgpt_account_id"), user = Str(auth, "chatgpt_user_id"), plan = Str(auth, "chatgpt_plan_type");
            string accessEmail = Str(Obj(accessClaims, "https://api.openai.com/profile"), "email");
            if (email.Length > 0 && accessEmail.Length > 0 && !String.Equals(email.Trim(), accessEmail.Trim(), StringComparison.OrdinalIgnoreCase))
                throw new FormatException("授权服务返回的账号身份不一致。");
            string idUser = Str(idAuth, "chatgpt_user_id");
            if (user.Length > 0 && idUser.Length > 0 && user != idUser) throw new FormatException("授权服务返回的账号身份不一致。");
            if (user.Length == 0) user = idUser;
            if (account.Length == 0) account = Str(idAuth, "chatgpt_account_id");
            if (email.Length == 0) email = Str(Obj(accessClaims, "https://api.openai.com/profile"), "email");
            if (account.Length == 0 || id.Length == 0) throw new FormatException("授权结果缺少账号身份信息，未保留此次凭据。");
            bool unverifiedEmail = ExplicitlyUnverified(claims, "email_verified") ||
                ExplicitlyUnverified(Obj(accessClaims, "https://api.openai.com/profile"), "email_verified");
            if (ExpectedPhone.Length > 0) {
                bool idConfirmed, accessConfirmed;
                if (!PhoneEvidenceAgrees(claims, ExpectedPhone, out idConfirmed) || !PhoneEvidenceAgrees(accessClaims, ExpectedPhone, out accessConfirmed))
                    throw new FormatException("官方授权中的手机号与所选记录不一致或未通过验证。");
                if ((!idConfirmed && !accessConfirmed) || user.Length == 0)
                    throw new FormatException("官方授权没有返回可核对的手机号。可先在 ChatGPT 绑定并验证邮箱，再用该邮箱添加记录。");
                if (unverifiedEmail) email = "";
            } else if (email.Length == 0 || unverifiedEmail) {
                throw new FormatException("授权结果缺少可核对的登录邮箱，未保留此次凭据。");
            }
            if (ExpectedEmail.Length > 0 && !String.Equals(ExpectedEmail.Trim(), email.Trim(), StringComparison.OrdinalIgnoreCase)) throw new FormatException("登录账号与选择的历史账号不同，未保留此次凭据。请退出网页中的其他账号后重试。");
            now = now.ToUniversalTime();
            DateTime expires = AccessExpiry(accessClaims, p, now);
            return new LoginCredential(Provider, email, access, refresh, id, account, user, plan, now, expires, ClientId, Str(p, "token_type"), Str(p, "scope"), ExpectedPhone);
        }
        private static bool ExplicitlyUnverified(Dictionary<string, object> claims, string key)
        {
            object value;
            return claims != null && claims.TryGetValue(key, out value) && (!(value is bool) || !(bool)value);
        }
        private static bool PhoneEvidenceAgrees(Dictionary<string, object> claims, string expected, out bool confirmed)
        {
            confirmed = false;
            if (claims == null) return true;
            object phone, verified;
            bool hasNumber = claims.TryGetValue("phone_number", out phone);
            bool hasVerification = claims.TryGetValue("phone_number_verified", out verified);
            if (hasNumber && NormalizePhone(phone as string) != expected) return false;
            if (hasVerification && (!(verified is bool) || !(bool)verified)) return false;
            confirmed = hasNumber && hasVerification;
            return true;
        }
        public LoginCredential Exchange(string callback) {
            Dictionary<string, object> p = TakeExchange(callback);
            // Redirects are disabled: a token exchange never sends codes to another host.
            ServicePointManager.SecurityProtocol |= (SecurityProtocolType)3072;
            HttpWebRequest request = (HttpWebRequest)WebRequest.Create(TokenEndpoint); request.Method = "POST"; request.AllowAutoRedirect = false; request.Timeout = 30000; request.ReadWriteTimeout = 30000;
            request.Accept = "application/json"; request.ContentType = "application/x-www-form-urlencoded";
            byte[] body = Encoding.UTF8.GetBytes(Form(p)); request.ContentLength = body.Length;
            try {
                using (Stream output = request.GetRequestStream()) output.Write(body, 0, body.Length);
                using (HttpWebResponse response = (HttpWebResponse)request.GetResponse()) {
                    if (response.StatusCode != HttpStatusCode.OK) throw new FormatException("授权交换失败，请重新登录。");
                    using (Stream stream = response.GetResponseStream()) using (MemoryStream bytes = new MemoryStream()) { byte[] b = new byte[4096]; int n; while ((n = stream.Read(b, 0, b.Length)) > 0) { if (bytes.Length + n > 1048576) throw new FormatException("授权响应过大。"); bytes.Write(b, 0, n); } return ParseTokens(Encoding.UTF8.GetString(bytes.ToArray()), DateTime.UtcNow); }
                }
            } catch (WebException e) { HttpWebResponse response = e.Response as HttpWebResponse; string code = response == null ? "网络连接失败" : "HTTP " + (int)response.StatusCode; if (response != null) response.Dispose(); throw new FormatException("授权交换失败（" + code + "），请检查网络后重新登录。", null); }
            finally { Array.Clear(body, 0, body.Length); }
        }
        internal static LoginCredential RefreshOpenAi(LoginCredential prior, CancellationToken cancellation)
        {
            if (prior == null || prior.Provider != LoginProvider.OpenAI || prior.ClientId != OpenAiClientId ||
                String.IsNullOrWhiteSpace(prior.Refresh)) throw new UnauthorizedAccessException("本机授权已失效，请重新登录。");
            cancellation.ThrowIfCancellationRequested();
            ServicePointManager.SecurityProtocol |= (SecurityProtocolType)3072;
            HttpWebRequest request = (HttpWebRequest)WebRequest.Create(OpenAiTokenEndpoint);
            request.Method = "POST";
            request.AllowAutoRedirect = false;
            request.Timeout = request.ReadWriteTimeout = 25000;
            request.ContentType = request.Accept = "application/json";
            byte[] body = Encoding.UTF8.GetBytes(Json().Serialize(new Dictionary<string, object> {
                { "grant_type", "refresh_token" }, { "client_id", OpenAiClientId }, { "refresh_token", prior.Refresh }
            }));
            request.ContentLength = body.Length;
            using (cancellation.Register(request.Abort))
            try {
                using (Stream output = request.GetRequestStream()) output.Write(body, 0, body.Length);
                using (HttpWebResponse response = (HttpWebResponse)request.GetResponse())
                {
                    if (response.StatusCode != HttpStatusCode.OK) throw new IOException("暂时无法刷新登录。");
                    return ParseRefreshedOpenAi(prior, ReadLimited(response, 1048576), DateTime.UtcNow);
                }
            } catch (WebException error) {
                using (HttpWebResponse response = error.Response as HttpWebResponse) {
                    cancellation.ThrowIfCancellationRequested();
                    if (response != null && (response.StatusCode == HttpStatusCode.Unauthorized ||
                        (response.StatusCode == HttpStatusCode.BadRequest && RefreshRejected(ReadLimited(response, 16384)))))
                        throw new UnauthorizedAccessException("官方授权已失效，请重新登录。");
                }
                throw new IOException("暂时无法刷新登录，请稍后重试。");
            } finally { Array.Clear(body, 0, body.Length); }
        }
        private static bool RefreshRejected(string json)
        {
            Dictionary<string, object> response;
            try { response = Json().DeserializeObject(json) as Dictionary<string, object>; }
            catch (ArgumentException) { return false; }
            catch (InvalidOperationException) { return false; }
            string code = Str(Obj(response, "error"), "code");
            if (code.Length == 0) code = Str(response, "error");
            return code == "invalid_grant" || code == "refresh_token_expired" || code == "refresh_token_reused" || code == "refresh_token_invalidated";
        }
        private static string ReadLimited(HttpWebResponse response, int limit)
        {
            using (Stream stream = response.GetResponseStream())
            using (MemoryStream bytes = new MemoryStream())
            {
                byte[] buffer = new byte[4096]; int read;
                while (stream != null && (read = stream.Read(buffer, 0, buffer.Length)) > 0) {
                    if (bytes.Length + read > limit) throw new IOException("授权服务响应过大。");
                    bytes.Write(buffer, 0, read);
                }
                return Encoding.UTF8.GetString(bytes.GetBuffer(), 0, (int)bytes.Length);
            }
        }
        internal static LoginCredential ParseRefreshedOpenAi(LoginCredential prior, string json, DateTime now)
        {
            Dictionary<string, object> token;
            try { token = Json().DeserializeObject(json) as Dictionary<string, object>; }
            catch (ArgumentException) { throw new IOException("授权服务未返回可用的新凭据。"); }
            catch (InvalidOperationException) { throw new IOException("授权服务未返回可用的新凭据。"); }
            string access = Str(token, "access_token"), id = Str(token, "id_token"), refresh = Str(token, "refresh_token");
            if (access.Length == 0) throw new IOException("授权服务未返回新的访问令牌。");
            Dictionary<string, object> accessClaims = Claims(access), idClaims = Claims(id);
            Dictionary<string, object> auth = Obj(accessClaims, "https://api.openai.com/auth"), idAuth = Obj(idClaims, "https://api.openai.com/auth");
            string account = Str(auth, "chatgpt_account_id"), user = Str(auth, "chatgpt_user_id");
            string email = Str(Obj(accessClaims, "https://api.openai.com/profile"), "email"), idEmail = Str(idClaims, "email");
            string oldSubject = Str(Claims(prior.Access), "sub"), subject = Str(accessClaims, "sub");
            if (oldSubject.Length == 0) oldSubject = Str(Claims(prior.IdToken), "sub");
            CheckRefreshedOwner(prior, user, email);
            CheckRefreshedOwner(prior, Str(idAuth, "chatgpt_user_id"), idEmail);
            bool phoneConfirmed;
            if (prior.VerifiedPhone.Length > 0 && (!PhoneEvidenceAgrees(accessClaims, prior.VerifiedPhone, out phoneConfirmed) ||
                !PhoneEvidenceAgrees(idClaims, prior.VerifiedPhone, out phoneConfirmed)))
                throw new UnauthorizedAccessException("刷新的授权手机号与原记录不一致，请重新登录。");
            bool sameSubject = oldSubject.Length > 0 && oldSubject == subject;
            if (account != prior.AccountId || (prior.UserId.Length > 0 && user != prior.UserId) ||
                (oldSubject.Length > 0 && subject.Length > 0 && !sameSubject) ||
                (prior.UserId.Length == 0 && !sameSubject && email.Length == 0 && idEmail.Length == 0))
                throw new UnauthorizedAccessException("刷新的授权与当前用户或工作空间不一致，请重新登录。");
            if (Str(idAuth, "chatgpt_account_id") != account) id = "";
            now = now.ToUniversalTime();
            DateTime expiry = AccessExpiry(accessClaims, token, now);
            return new LoginCredential(prior.Provider, prior.Email, access, refresh.Length == 0 ? prior.Refresh : refresh,
                id.Length == 0 ? prior.IdToken : id, account, user, Str(auth, "chatgpt_plan_type"),
                now, expiry, prior.ClientId, prior.TokenType, prior.Scope, prior.VerifiedPhone);
        }
        private static void CheckRefreshedOwner(LoginCredential prior, string user, string email)
        {
            if ((prior.UserId.Length > 0 && user.Length > 0 && user != prior.UserId) ||
                (email.Length > 0 && (prior.Email.Length > 0 || prior.VerifiedPhone.Length == 0) &&
                    !String.Equals(email.Trim(), prior.Email.Trim(), StringComparison.OrdinalIgnoreCase)))
                throw new UnauthorizedAccessException("刷新的授权与原用户不一致，请重新登录。");
        }
        private static DateTime AccessExpiry(Dictionary<string, object> claims, Dictionary<string, object> reply, DateTime now)
        {
            object raw; long value;
            DateTime epoch = new DateTime(1970, 1, 1, 0, 0, 0, DateTimeKind.Utc);
            DateTime? expiry = null;
            if (claims != null && claims.TryGetValue("exp", out raw) &&
                Int64.TryParse(Convert.ToString(raw, CultureInfo.InvariantCulture), NumberStyles.None, CultureInfo.InvariantCulture, out value) &&
                value > 0 && value <= 253402300799L) expiry = epoch.AddSeconds(value);
            if (reply != null && reply.TryGetValue("expires_in", out raw) &&
                Int64.TryParse(Convert.ToString(raw, CultureInfo.InvariantCulture), NumberStyles.None, CultureInfo.InvariantCulture, out value) &&
                value > 0 && value <= 31536000)
            {
                DateTime relative = now.AddSeconds(value);
                if (!expiry.HasValue || relative < expiry.Value) expiry = relative;
            }
            if (!expiry.HasValue || expiry <= now) throw new IOException("授权服务未返回有效的访问令牌到期时间。");
            return expiry.Value;
        }
        public static bool AllowsFill(Uri uri) {
            return uri != null && uri.Scheme == "https" && uri.IsDefaultPort && uri.UserInfo.Length == 0 && uri.Host == "auth.openai.com";
        }
    }

    public sealed class LoginCredential
    {
        public readonly LoginProvider Provider;
        public readonly string Email, Access, Refresh, IdToken, AccountId, UserId, Plan, ClientId, VerifiedPhone;
        public readonly DateTime Created, Expires;
        private readonly string tokenType, scope;
        internal string TokenType { get { return tokenType; } }
        internal string Scope { get { return scope; } }
        public string DisplayIdentity { get { return VerifiedPhone.Length > 0 ? VerifiedPhone : Email; } }
        internal bool CanExport { get { return Email.Length > 0 && MatchesWorkspaceForExport; } }
        internal bool MatchesWorkspaceForExport {
            get {
                Dictionary<string, object> auth = OAuthLogin.Obj(OAuthLogin.Claims(IdToken), "https://api.openai.com/auth");
                string id = OAuthLogin.Str(auth, "chatgpt_account_id");
                string user = OAuthLogin.Str(auth, "chatgpt_user_id");
                return id == AccountId && (UserId.Length == 0 || user.Length == 0 || user == UserId);
            }
        }
        public LoginCredential(LoginProvider provider, string email, string access, string refresh, string id, string account, string user, string plan, DateTime created, DateTime expires, string clientId, string tokenType = "", string scope = "", string verifiedPhone = "") { Provider = provider; Email = email; Access = access; Refresh = refresh; IdToken = id; AccountId = account; UserId = user; Plan = plan; Created = created; Expires = expires; ClientId = clientId; this.tokenType = tokenType; this.scope = scope; VerifiedPhone = verifiedPhone; }
        private static string Stamp(DateTime d) { return d.ToUniversalTime().ToString("yyyy-MM-dd'T'HH:mm:ss'Z'", CultureInfo.InvariantCulture); }
        public string Export(bool sub2api) {
            if (Email.Length == 0) throw new FormatException("导出需要经过核对的登录邮箱。请先在官方页面绑定邮箱，再重新登录。");
            if (!MatchesWorkspaceForExport) throw new FormatException("导出前请在官方网页重新登录当前工作空间。");
            if (DateTime.UtcNow >= Expires) throw new FormatException("登录令牌已到期，请重新登录后导出。");
            Dictionary<string, object> p = new Dictionary<string, object> { {"access_token", Access}, {"refresh_token", Refresh} };
            if (!sub2api) {
                p["id_token"] = IdToken; p["email"] = Email;
                p["type"] = "codex"; p["last_refresh"] = Stamp(Created); p["expired"] = Stamp(Expires);
                p["account_id"] = AccountId;
                if (Plan.Length > 0) p["plan_type"] = Plan;
                return OAuthLogin.Json().Serialize(p);
            }
            p["id_token"] = IdToken; p["email"] = Email;
            p["client_id"] = ClientId; p["expires_at"] = Stamp(Expires); p["chatgpt_account_id"] = AccountId;
            if (UserId.Length > 0) p["chatgpt_user_id"] = UserId;
            if (Plan.Length > 0) p["plan_type"] = Plan;
            var extra = new Dictionary<string, object> { { "email", Email } };
            Dictionary<string, object> account = new Dictionary<string, object> { {"name", Email}, {"platform", "openai"}, {"type", "oauth"}, {"credentials", p}, {"extra", extra}, {"concurrency", 1}, {"priority", 1}, {"rate_multiplier", 1}, {"auto_pause_on_expired", true} };
            return OAuthLogin.Json().Serialize(new Dictionary<string, object> { {"type", "sub2api-data"}, {"version", 1}, {"exported_at", Stamp(DateTime.UtcNow)}, {"proxies", new object[0]}, {"accounts", new object[] {account}} });
        }
    }
}
