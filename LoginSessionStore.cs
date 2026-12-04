using System;
using System.Collections.Generic;
using System.IO;
using System.Security.Cryptography;
using System.Text;
using System.Threading;

namespace AccountSplit2FA
{
    internal sealed class SavedLogin
    {
        public readonly Guid SessionId;
        public readonly LoginCredential Credential;

        public SavedLogin(Guid sessionId, LoginCredential credential)
        {
            SessionId = sessionId;
            Credential = credential;
        }
    }

    // An independent CurrentUser DPAPI file per historical record. Neither history
    // persistence nor its encrypted transfer format contains these OAuth tokens.
    internal sealed class LoginSessionStore
    {
        private const int MaxBytes = 262144;
        private const string Magic = "AVMS0001";
        private readonly string directory;
        private readonly Func<LoginCredential, CancellationToken, LoginCredential> refresh;

        public LoginSessionStore(string historyPath, Func<LoginCredential, CancellationToken, LoginCredential> refresh = null)
        {
            directory = Path.GetFullPath(historyPath) + ".sessions";
            this.refresh = refresh ?? OAuthLogin.RefreshOpenAi;
        }

        private string PathFor(Guid id) { return Path.Combine(directory, id.ToString("N") + ".bin"); }

        public SavedLogin SaveNew(HistoryEntry record, LoginCredential credential, Func<HistoryEntry> recheck = null)
        {
            CheckOwner(record, credential);
            string path = PathFor(record.Id);
            return Locked(path, CancellationToken.None, delegate {
                if (recheck != null && !record.HasSameCredentials(recheck()))
                    throw new UnauthorizedAccessException("当前历史记录已更改。");
                CheckOwner(record, credential);
                SavedLogin login = new SavedLogin(Guid.NewGuid(), credential);
                Write(path, Binding(record), login);
                return login;
            });
        }

        public SavedLogin Restore(HistoryEntry record, CancellationToken cancellation, string rejectedAccess = null,
            Guid? expectedSessionId = null, Func<HistoryEntry> recheck = null)
        {
            string path = PathFor(record.Id), binding = Binding(record);
            return Locked(path, cancellation, delegate {
                SavedLogin login = Read(path, binding);
                if (login == null || (expectedSessionId.HasValue && login.SessionId != expectedSessionId)) return null;
                if (recheck != null && !record.HasSameCredentials(recheck())) return null;
                CheckOwner(record, login.Credential);
                if (login.Credential.Expires > DateTime.UtcNow.AddMinutes(1) && rejectedAccess != login.Credential.Access) return login;
                try {
                    LoginCredential replacement = refresh(login.Credential, cancellation);
                    CheckOwner(record, replacement);
                    if (replacement.AccountId != login.Credential.AccountId) throw new UnauthorizedAccessException("登录刷新返回不同工作空间。");
                    if (recheck != null && !record.HasSameCredentials(recheck())) {
                        File.Delete(path);
                        return null;
                    }
                    SavedLogin result = new SavedLogin(login.SessionId, replacement);
                    Write(path, binding, result);
                    return result;
                } catch (UnauthorizedAccessException) {
                    File.Delete(path);
                    throw;
                }
            });
        }

        public bool IsCurrent(HistoryEntry record, SavedLogin expected)
        {
            string path = PathFor(record.Id), binding = Binding(record);
            // Atomic replacement permits a lock-free read. The write path independently
            // needs the mutation lock before every refresh or removal.
            SavedLogin current = Read(path, binding);
            return current != null && current.SessionId == expected.SessionId &&
                current.Credential.Access == expected.Credential.Access;
        }

        public void Remove(HistoryEntry record, Guid? expected)
        {
            string path = PathFor(record.Id);
            Locked<object>(path, CancellationToken.None, delegate {
                if (expected.HasValue) {
                    SavedLogin current = Read(path, Binding(record));
                    if (current != null && current.SessionId != expected.Value)
                        throw new InvalidOperationException("本机登录已在另一窗口更新。");
                }
                File.Delete(path);
                return null;
            });
        }

        public void Prune(IList<HistoryEntry> active, Func<Guid, HistoryEntry> recheck)
        {
            if (!Directory.Exists(directory)) return;
            Dictionary<Guid, HistoryEntry> entries = new Dictionary<Guid, HistoryEntry>();
            foreach (HistoryEntry entry in active) entries[entry.Id] = entry;
            foreach (string path in Directory.EnumerateFiles(directory, "*.bin"))
            {
                Guid id;
                if (!Guid.TryParseExact(Path.GetFileNameWithoutExtension(path), "N", out id)) continue;
                try {
                    HistoryEntry entry;
                    if (entries.TryGetValue(id, out entry) && Read(path, Binding(entry)) != null) continue;
                    Locked<object>(path, CancellationToken.None, delegate {
                        HistoryEntry latest = recheck(id);
                        if (latest == null || Read(path, Binding(latest)) == null) File.Delete(path);
                        return null;
                    }, 0);
                } catch (Exception error) {
                    if (!(error is IOException || error is UnauthorizedAccessException || error is CryptographicException ||
                        error is System.Security.SecurityException)) throw;
                }
            }
        }

        private static void CheckOwner(HistoryEntry record, LoginCredential credential)
        {
            if (record == null || record.IsExpired(DateTime.UtcNow) || credential == null ||
                credential.Provider != LoginProvider.OpenAI || credential.ClientId != OAuthLogin.OpenAiClientId)
                throw new UnauthorizedAccessException("本机登录与当前历史记录不一致。");
            string phone = OAuthLogin.NormalizePhone(record.Account);
            bool matches = phone.Length == 0
                ? credential.VerifiedPhone.Length == 0 && credential.Email.Length > 0 && String.Equals(record.Account.Trim(), credential.Email.Trim(), StringComparison.OrdinalIgnoreCase)
                : phone == credential.VerifiedPhone && credential.UserId.Length > 0;
            if (!matches)
                throw new UnauthorizedAccessException("本机登录与当前历史记录不一致。");
        }

        private static string Binding(HistoryEntry record)
        {
            using (MemoryStream stream = new MemoryStream())
            {
                try {
                    using (BinaryWriter writer = new BinaryWriter(stream, Encoding.UTF8, true)) {
                        writer.Write(record.Id.ToByteArray()); writer.Write(record.Account); writer.Write(record.Password); writer.Write(record.Secret);
                        writer.Write(record.Issuer); writer.Write(record.Algorithm); writer.Write(record.Digits); writer.Write(record.Period);
                        writer.Write((int)record.InputKind); writer.Write((int)record.OtpKind); writer.Write(record.Counter);
                    }
                    using (SHA256 hash = SHA256.Create()) return Convert.ToBase64String(hash.ComputeHash(stream.GetBuffer(), 0, (int)stream.Length));
                } finally { Array.Clear(stream.GetBuffer(), 0, (int)stream.Length); }
            }
        }

        private static byte[] Entropy(string path)
        {
            using (SHA256 hash = SHA256.Create()) return hash.ComputeHash(Encoding.UTF8.GetBytes(Magic + path.ToUpperInvariant()));
        }

        private static T Locked<T>(string path, CancellationToken cancellation, Func<T> action, int timeout = 30000)
        {
            using (Mutex mutex = new Mutex(false, "Local\\AccountVerificationManager-Session-" + Convert.ToBase64String(Entropy(path)).Replace('/', '_')))
            {
                bool taken = false;
                try {
                    DateTime deadline = DateTime.UtcNow.AddMilliseconds(timeout);
                    do {
                        cancellation.ThrowIfCancellationRequested();
                        int wait = (int)Math.Max(0, Math.Min(100, (deadline - DateTime.UtcNow).TotalMilliseconds));
                        try { taken = mutex.WaitOne(wait); } catch (AbandonedMutexException) { taken = true; }
                    } while (!taken && DateTime.UtcNow < deadline);
                    if (!taken) {
                        if (timeout == 0) return default(T);
                        throw new IOException("另一个窗口正在更新本机登录，请稍后重试。");
                    }
                    return action();
                } finally { if (taken) mutex.ReleaseMutex(); }
            }
        }

        private static SavedLogin Read(string path, string binding)
        {
            byte[] plain = null;
            try {
                using (FileStream file = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read | FileShare.Delete)) {
                    if (file.Length <= 0 || file.Length > MaxBytes) throw new InvalidDataException("本机登录文件大小异常。");
                    byte[] box = new byte[(int)file.Length];
                    int offset = 0, read;
                    while (offset < box.Length && (read = file.Read(box, offset, box.Length - offset)) > 0) offset += read;
                    if (offset != box.Length) throw new InvalidDataException("本机登录文件不完整。");
                    plain = ProtectedData.Unprotect(box, Entropy(path), DataProtectionScope.CurrentUser);
                }
                using (BinaryReader reader = new BinaryReader(new MemoryStream(plain, false), Encoding.UTF8)) {
                    if (reader.ReadString() != Magic) throw new InvalidDataException("本机登录文件格式无效。");
                    if (reader.ReadString() != binding) return null;
                    Guid session = new Guid(reader.ReadBytes(16));
                    string email = reader.ReadString(), access = reader.ReadString(), refresh = reader.ReadString(), id = reader.ReadString(),
                        account = reader.ReadString(), user = reader.ReadString(), plan = reader.ReadString();
                    DateTime created = new DateTime(reader.ReadInt64(), DateTimeKind.Utc), expires = new DateTime(reader.ReadInt64(), DateTimeKind.Utc);
                    string tokenType = reader.ReadString(), scope = reader.ReadString();
                    string phone = reader.BaseStream.Position < reader.BaseStream.Length ? reader.ReadString() : "";
                    if (session == Guid.Empty || reader.BaseStream.Position != reader.BaseStream.Length || expires <= created ||
                        (email.Length == 0 && phone.Length == 0) || (phone.Length > 0 && (OAuthLogin.NormalizePhone(phone) != phone || user.Length == 0)) ||
                        access.Length == 0 || refresh.Length == 0 || account.Length == 0)
                        throw new InvalidDataException("本机登录文件内容无效。");
                    return new SavedLogin(session, new LoginCredential(LoginProvider.OpenAI, email, access, refresh, id, account, user, plan,
                        created, expires, OAuthLogin.OpenAiClientId, tokenType, scope, phone));
                }
            } catch (FileNotFoundException) { return null; }
            catch (DirectoryNotFoundException) { return null; }
            catch (ArgumentException) { throw new InvalidDataException("本机登录文件内容无效。"); }
            finally { if (plain != null) Array.Clear(plain, 0, plain.Length); }
        }

        private static void Write(string path, string binding, SavedLogin login)
        {
            LoginCredential c = login.Credential;
            string temporary = path + ".tmp." + Guid.NewGuid().ToString("N");
            using (MemoryStream stream = new MemoryStream())
            {
                try {
                    using (BinaryWriter writer = new BinaryWriter(stream, Encoding.UTF8, true)) {
                        writer.Write(Magic); writer.Write(binding); writer.Write(login.SessionId.ToByteArray());
                        writer.Write(c.Email); writer.Write(c.Access); writer.Write(c.Refresh); writer.Write(c.IdToken);
                        writer.Write(c.AccountId); writer.Write(c.UserId); writer.Write(c.Plan);
                        writer.Write(c.Created.ToUniversalTime().Ticks); writer.Write(c.Expires.ToUniversalTime().Ticks);
                        writer.Write(c.TokenType); writer.Write(c.Scope);
                        if (c.VerifiedPhone.Length > 0) writer.Write(c.VerifiedPhone);
                    }
                    byte[] plain = stream.ToArray(), box;
                    try { box = ProtectedData.Protect(plain, Entropy(path), DataProtectionScope.CurrentUser); }
                    finally { Array.Clear(plain, 0, plain.Length); }
                    if (box.Length > MaxBytes) throw new IOException("本机登录文件过大。");
                    Directory.CreateDirectory(Path.GetDirectoryName(path));
                    using (FileStream file = new FileStream(temporary, FileMode.CreateNew, FileAccess.Write, FileShare.None)) {
                        file.Write(box, 0, box.Length); file.Flush(true);
                    }
                    if (File.Exists(path)) File.Replace(temporary, path, null);
                    else File.Move(temporary, path);
                } finally {
                    Array.Clear(stream.GetBuffer(), 0, (int)stream.Length);
                    if (File.Exists(temporary)) File.Delete(temporary);
                }
            }
        }
    }
}
