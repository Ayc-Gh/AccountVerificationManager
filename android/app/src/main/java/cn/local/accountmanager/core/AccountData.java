package cn.local.accountmanager.core;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public final class AccountData implements AutoCloseable {
    public enum Kind { RECORD, SECRET, URI, ACCOUNT_ONLY }
    private static final int MAX_ACCOUNT_FIELD_LENGTH = 32768;
    public final String account, password, secret, firstSeparator, lastSeparator;
    public final Kind kind;
    public final String issuer;
    public final OtpParameters otp;
    private byte[] key;

    public AccountData(String account, String password, String secret, String first, String last) {
        this(account, password, secret, first, last, Kind.RECORD, "", OtpParameters.DEFAULT);
    }

    public AccountData(String account, String password, String secret, String first, String last, Kind kind, String issuer, OtpParameters otp) {
        if (account == null || password == null || secret == null || first == null || last == null || kind == null || issuer == null)
            throw new IllegalArgumentException("识别结果字段不完整。");
        if (kind == Kind.RECORD && (account.isEmpty() || password.isEmpty() || first.isEmpty() || last.isEmpty()))
            throw new IllegalArgumentException("账号记录字段不完整。");
        if ((kind == Kind.SECRET || kind == Kind.URI) && (!password.isEmpty() || !first.isEmpty() || !last.isEmpty()))
            throw new IllegalArgumentException("独立密钥或 URI 中不能包含密码和分隔符。");
        if (kind != Kind.ACCOUNT_ONLY && otp == null) throw new IllegalArgumentException("缺少验证参数。");
        if (kind == Kind.SECRET && (!account.isEmpty() || !issuer.isEmpty() || !otp.equals(OtpParameters.DEFAULT)))
            throw new IllegalArgumentException("独立密钥的参数无效。");
        this.account = account;
        this.password = password;
        if (kind == Kind.ACCOUNT_ONLY) {
            validateAccountOnly(account, password, secret, first, last, issuer, otp);
            this.secret = "";
            key = new byte[0];
        } else {
            String normalized = Base32.normalize(secret);
            key = Base32.decode(normalized);
            int padding = normalized.indexOf('=');
            this.secret = padding < 0 ? normalized : normalized.substring(0, padding);
        }
        firstSeparator = first;
        lastSeparator = last;
        this.kind = kind; this.issuer = issuer; this.otp = otp;
    }

    public static AccountData accountOnly(String account, String password) {
        return new AccountData(trimAccount(account == null ? "" : account), password,
                "", "", "", Kind.ACCOUNT_ONLY, "", null);
    }

    static void validateAccountOnly(String account, String password, String secret, String first,
                                    String last, String issuer, OtpParameters otp) {
        if (account == null || account.isEmpty()) throw new IllegalArgumentException("请输入账号。");
        if (password == null) throw new IllegalArgumentException("密码字段无效。");
        if (account.length() > MAX_ACCOUNT_FIELD_LENGTH || password.length() > MAX_ACCOUNT_FIELD_LENGTH)
            throw new IllegalArgumentException("账号或密码过长。");
        if (account.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("账号不能包含控制字符。");
        if (password.indexOf('\r') >= 0 || password.indexOf('\n') >= 0 || password.indexOf('\0') >= 0)
            throw new IllegalArgumentException("密码不能包含换行或空字符。");
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(account) || !StandardCharsets.UTF_8.newEncoder().canEncode(password))
            throw new IllegalArgumentException("账号或密码包含无效字符。");
        if (!account.equals(trimAccount(account)) || !"".equals(secret) || !"".equals(first) || !"".equals(last)
                || !"".equals(issuer) || otp != null) throw new IllegalArgumentException("手动新增的账号记录字段不一致。");
    }

    private static String trimAccount(String value) {
        int start = 0, end = value.length();
        while (start < end && accountSpace(value.charAt(start))) start++;
        while (end > start && accountSpace(value.charAt(end - 1))) end--;
        return value.substring(start, end);
    }

    private static boolean accountSpace(char value) {
        // Match .NET's Unicode whitespace for cross-platform manual records.
        return Character.isSpaceChar(value) || value == 0x85 || (value >= '\t' && value <= '\r');
    }

    public boolean hasOtp() { return kind != Kind.ACCOUNT_ONLY; }

    public String code(long seconds) {
        if (key == null) throw new IllegalStateException("该结果已清除，请重新解析。");
        return hasOtp() ? Totp.generate(key, seconds, otp) : "";
    }

    public String copyAll(long seconds) {
        return copyFields(true, seconds);
    }

    public String copyGroup(long seconds) { return copyFields(false, seconds); }

    private String copyFields(boolean includeSecret, long seconds) {
        if (!hasOtp()) return "账号：" + account + (password.isEmpty() ? "" : "\n密码：" + password);
        StringBuilder out = new StringBuilder();
        if (!issuer.isEmpty()) out.append("发行方：").append(issuer).append('\n');
        if (!account.isEmpty()) out.append("账号：").append(account).append('\n');
        if (!password.isEmpty()) out.append("密码：").append(password).append('\n');
        if (includeSecret) {
            out.append("2FA密钥：").append(secret).append('\n');
            if (kind == Kind.URI) out.append("验证参数：").append(otp.description()).append('\n');
        }
        return out.append("验证码：").append(code(seconds)).toString();
    }

    public String displayName() {
        if (!issuer.isEmpty() && !account.isEmpty()) return issuer + " · " + account;
        if (!account.isEmpty()) return account;
        if (!issuer.isEmpty()) return issuer;
        return kind == Kind.SECRET ? "独立 2FA 密钥" : "Authenticator URI";
    }

    public String typeDescription() {
        return switch (kind) {
            case RECORD -> "账号记录";
            case SECRET -> "纯 2FA 密钥";
            case URI -> "Authenticator URI";
            case ACCOUNT_ONLY -> "仅账号和密码";
        };
    }

    public String originalText() {
        return switch (kind) {
            case RECORD -> account + firstSeparator + password + lastSeparator + ((!issuer.isEmpty() || !otp.equals(OtpParameters.DEFAULT)) ? AuthenticatorUri.format(this) : secret);
            case SECRET -> secret;
            case URI -> AuthenticatorUri.format(this);
            case ACCOUNT_ONLY -> "";
        };
    }

    public AccountData replaceOtp(String text) {
        if (!hasOtp()) throw new IllegalArgumentException("这条账号记录通过服务方获取验证码。");
        try (AccountData incoming = SmartParser.parse(text, null)) {
            if (incoming.kind == Kind.RECORD) throw new IllegalArgumentException("请只粘贴新 2FA 密钥或 Authenticator URI。");
            boolean uri = incoming.kind == Kind.URI;
            Kind nextKind = kind == Kind.RECORD ? Kind.RECORD : uri || kind == Kind.URI ? Kind.URI : Kind.SECRET;
            return new AccountData(account, password, incoming.secret, firstSeparator, lastSeparator, nextKind,
                    uri ? incoming.issuer : issuer, uri ? incoming.otp : otp);
        }
    }

    @Override public void close() {
        if (key != null) { Arrays.fill(key, (byte) 0); key = null; }
    }
}
