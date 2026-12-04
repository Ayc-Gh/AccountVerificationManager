package cn.local.accountmanager;

import android.content.ContentResolver;
import android.net.Uri;
import android.os.SystemClock;
import cn.local.accountmanager.core.*;
import cn.local.accountmanager.storage.AuthorizedSessionStore;
import cn.local.accountmanager.storage.HistoryRepository;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** The active login view and its cancellable network operations. */
final class LoginFlow implements AutoCloseable {
    interface Listener { void updated(); }
    interface ManagedGateway {
        default AccountDashboard.Snapshot read(OAuthLogin.Credential grant,AccountDashboard.Request request) throws IOException {
            return AccountDashboard.read(grant,request);
        }
        default OAuthLogin.Credential refresh(OAuthLogin.Credential grant,AccountDashboard.Request request) throws IOException {
            return ManagedOpenAi.refresh(grant,request);
        }
        default AccountDashboard.MembersPage members(OAuthLogin.Credential grant,AccountDashboard.Request request,int offset) throws IOException {
            return AccountDashboard.readMembers(grant,request,offset);
        }
        default AccountDashboard.InvoicesPage invoices(OAuthLogin.Credential grant,AccountDashboard.Request request,
                                                        AccountDashboard.Workspace workspace) throws IOException {
            return AccountDashboard.readInvoices(grant,request,workspace);
        }
    }
    private static final ManagedGateway OFFICIAL=new ManagedGateway() {};
    static final String EXPIRED_NOTICE = "历史记录失效或登录超时，请重新开始。";
    private static final String RESET_UNCONFIRMED = "重置结果未确认。可核对当前用量和重置卡，或重试上一次操作。";
    // A rotating Activity can retain the outcome without retaining the record or OAuth credentials.
    static final class EndNotice { volatile String text; volatile boolean authorizationRemovalFailed; }
    final EndNotice endNotice = new EndNotice();
    static final class ExportRequest {
        private static final int FIRST_CODE = 0x4000;
        private static final int CODE_MASK = 0x3fff;
        private static final AtomicInteger sequence = new AtomicInteger();
        final int code = FIRST_CODE + (sequence.getAndIncrement() & CODE_MASK);
        final boolean sub2api;
        private boolean writing;
        ExportRequest(boolean sub2api){this.sub2api=sub2api;}
        static boolean ownsCode(int code){return code>=FIRST_CODE && code<=FIRST_CODE+CODE_MASK;}
    }
    private volatile ExportRequest export;
    static volatile LoginFlow active;
    final OAuthLogin login;
    final String recordId, original;
    final HistoryRepository history;
    private final AuthorizedSessionStore authorizationStore;
    private final ManagedGateway gateway;
    final boolean autofill;
    volatile OAuthLogin.Credential credential;
    volatile String notice="请在官方网页完成登录与授权。";
    volatile Listener listener;
    volatile boolean closed;
    final AtomicBoolean exchanging=new AtomicBoolean();
    volatile AccountDashboard.Snapshot dashboard;
    volatile String dashboardNotice="";
    private volatile AccountDashboard.Request dashboardRequest;
    private volatile AccountDashboard.Request managedRequest;
    private volatile boolean remembered;
    private boolean releaseWhenManagedEnds;
    private long refreshRetryAt;
    private volatile ResetIntent unresolvedReset;
    private record ResetIntent(String requestId, String creditId) {}
    private ServerSocket server;
    private final android.os.Handler expiry=new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable checkExpiry=new Runnable(){@Override public void run(){
        expireIfInvalid();
        if (!closed) expiry.postDelayed(this,1000);
    }};
    LoginFlow(HistoryRepository history,HistoryEntry entry,OAuthLogin.Provider provider,boolean autofill) {
        this(history,entry,provider,autofill,null);
    }
    LoginFlow(HistoryRepository history,HistoryEntry entry,OAuthLogin.Provider provider,boolean autofill,AuthorizedSessionStore store) {
        this(history,entry,provider,autofill,store,OFFICIAL);
    }
    LoginFlow(HistoryRepository history,HistoryEntry entry,OAuthLogin.Provider provider,boolean autofill,AuthorizedSessionStore store,
              ManagedGateway gateway) {
        this(history,entry,provider,autofill?OAuthLogin.Method.AUTOFILL:OAuthLogin.Method.MANUAL,autofill,store,gateway);
    }
    LoginFlow(HistoryRepository history,HistoryEntry entry,OAuthLogin.Provider provider,OAuthLogin.Method method,
              boolean autofill,AuthorizedSessionStore store) {
        this(history,entry,provider,method,autofill,store,OFFICIAL);
    }
    private LoginFlow(HistoryRepository history,HistoryEntry entry,OAuthLogin.Provider provider,OAuthLogin.Method method,
                      boolean autofill,AuthorizedSessionStore store,ManagedGateway gateway) {
        this.history=history;recordId=entry.id;original=entry.authorizationBinding();login=new OAuthLogin(provider,entry.account,method);
        this.autofill=autofill&&method==OAuthLogin.Method.AUTOFILL&&login.expectedPhone.isEmpty();
        authorizationStore=store;this.gateway=gateway;expiry.postDelayed(checkExpiry,1000);
    }
    HistoryEntry current(){
        if(closed||(!remembered&&System.currentTimeMillis()>=login.deadline)||history.failed())return null;
        HistoryEntry entry=history.find(recordId);
        return entry!=null&&entry.authorizationBinding().equals(original)?entry:null;
    }
    synchronized void expireIfInvalid(){
        if (closed) return;
        if (current()==null) { end(EXPIRED_NOTICE); return; }
        OAuthLogin.Credential selected=credential;
        long now=System.currentTimeMillis();
        if (selected!=null && selected.expires<=now) {
            if (!remembered) end(EXPIRED_NOTICE);
            else if (listener!=null && now>=refreshRetryAt) startRefresh();
        }
    }
    boolean remembered(){return remembered;}
    boolean managingAuthorization(){return managedRequest!=null;}
    void notifyChange(){Listener l=listener;if(l!=null)l.updated();}
    boolean isExporting(){return export!=null;}
    boolean dashboardBusy(){return dashboardRequest!=null || managedRequest!=null;}
    synchronized AccountDashboard.Snapshot dashboardFor(OAuthLogin.Credential selected) {
        return credential==selected?dashboard:null;
    }
    AccountDashboard.Request detailRequest(OAuthLogin.Credential selected) {
        return new AccountDashboard.Request(()->ownsCredential(selected));
    }
    AccountDashboard.MembersPage readMembers(OAuthLogin.Credential grant,AccountDashboard.Request request,int offset) throws IOException {
        return gateway.members(grant,request,offset);
    }
    AccountDashboard.InvoicesPage readInvoices(OAuthLogin.Credential grant,AccountDashboard.Request request,
                                               AccountDashboard.Workspace workspace) throws IOException {
        return gateway.invoices(grant,request,workspace);
    }
    boolean canResetDashboard(AccountDashboard.Snapshot offered, long now) {
        return unresolvedReset==null && offered!=null && dashboard==offered && !dashboardBusy()
                && credential!=null && credential.expires>now && offered.hasAvailableCredit(now);
    }
    boolean resetUnresolved(){return unresolvedReset!=null;}
    boolean canRetryReset(){
        return resetUnresolved() && !dashboardBusy() && dashboard!=null
                && credential!=null && credential.expires>System.currentTimeMillis()
                && dashboard.readState()!=AccountDashboard.ReadState.REAUTHENTICATE;
    }
    private boolean ownsCredential(OAuthLogin.Credential selected) {
        return credential==selected && current()!=null && selected.expires>System.currentTimeMillis();
    }
    synchronized void refreshDashboard() {
        refreshDashboard(true);
    }
    private synchronized void refreshDashboard(boolean refreshIfRejected) {
        expireIfInvalid();
        OAuthLogin.Credential selected=credential;
        if (selected==null || dashboardBusy()) return;
        if (selected.expires<=System.currentTimeMillis()) {
            if (remembered && refreshIfRejected) startRefresh();
            return;
        }
        HistoryEntry expected=current();
        if (expected==null) return;
        AccountDashboard.Request request=new AccountDashboard.Request(()->ownsCredential(selected));
        dashboardRequest=request;
        dashboardNotice="正在刷新全部账号信息…";
        notifyChange();
        new Thread(()->{
            AccountDashboard.Snapshot result=null;
            String message="";
            try { result=gateway.read(selected,request); }
            catch (CancellationException ignored) { }
            catch (Exception ignored) { message="账号信息刷新失败，请重试。"; }
            completeDashboardRefresh(request,selected,expected,result,message,refreshIfRejected);
        },"account-information").start();
    }

    private synchronized void completeDashboardRefresh(AccountDashboard.Request request, OAuthLogin.Credential selected,
                                                        HistoryEntry expected, AccountDashboard.Snapshot result,
                                                        String message, boolean refreshIfRejected) {
        Long expires=result!=null && result.readState()==AccountDashboard.ReadState.READY ? result.subscriptionExpiresAt() : null;
        if (dashboardRequest==request && expires!=null && expires>System.currentTimeMillis() && expires!=expected.expiresAt
                && ownsCredential(selected) && selected.matchesIdentity(expected.account)) {
            history.syncSubscriptionExpiry(expected,expires,()->dashboardRequest==request && ownsCredential(selected),
                    saved->publishDashboardRefresh(request,selected,result,saved?message:"账号信息已刷新。本机保留时间保存失败。",
                            refreshIfRejected));
            return;
        }
        publishDashboardRefresh(request,selected,result,message,refreshIfRejected);
    }

    private synchronized void publishDashboardRefresh(AccountDashboard.Request request, OAuthLogin.Credential selected,
                                                       AccountDashboard.Snapshot result, String message, boolean refreshIfRejected) {
        if (dashboardRequest!=request) return;
        if (unresolvedReset!=null) message=message.isEmpty()?RESET_UNCONFIRMED:RESET_UNCONFIRMED+" "+message;
        publishDashboard(request,selected,result,message);
        if (refreshIfRejected && remembered && ownsCredential(selected) && result!=null
                && result.readState()==AccountDashboard.ReadState.REAUTHENTICATE) startRefresh();
    }

    synchronized void restore(OAuthLogin.Credential restored) {
        HistoryEntry entry=current();
        if (entry==null || credential!=null || !ManagedOpenAi.canPersist(restored) || !restored.matchesIdentity(entry.account)) return;
        remembered=true;
        credential=restored;
        notice="已恢复本机保存的登录。";
        if (restored.expires<=System.currentTimeMillis()) startRefresh(); else refreshDashboard();
    }

    private boolean ownsAuthorization(OAuthLogin.Credential selected) {
        return credential==selected && current()!=null;
    }

    private synchronized void startRefresh() {
        OAuthLogin.Credential selected=credential;
        if (!remembered || selected==null || dashboardBusy() || isExporting() || closed) return;
        AccountDashboard.Request request=new AccountDashboard.Request(()->ownsAuthorization(selected));
        managedRequest=request;
        refreshRetryAt=System.currentTimeMillis()+30000;
        dashboardNotice="正在更新授权…";
        notifyChange();
        new Thread(()->{
            try {
                OAuthLogin.Credential renewed=gateway.refresh(selected,request);
                if (!commitRefreshed(request,selected,renewed)) {
                    managedFailed(request,selected,null);
                }
            } catch (ManagedOpenAi.AuthorizationExpired expired) {
                clearRejectedAuthorization(request,selected);
            } catch (CancellationException ignored) {
                managedFailed(request,selected,null);
            } catch (Exception ignored) {
                managedFailed(request,selected,"暂时无法更新登录。请重试，或重新授权。");
            }
        },"authorization-refresh").start();
    }

    synchronized void releaseView(Listener view,boolean changingConfiguration) {
        if (listener!=view) return;
        listener=null;
        if (!changingConfiguration) {
            releaseWhenManagedEnds=true;
            finishReleasedView();
        }
    }

    private synchronized boolean finishReleasedView() {
        if (!releaseWhenManagedEnds || listener!=null || managedRequest!=null) return false;
        end(null);
        return true;
    }

    private boolean commitRefreshed(AccountDashboard.Request request,OAuthLogin.Credential previous,OAuthLogin.Credential updated)
            throws IOException,java.security.GeneralSecurityException {
        HistoryEntry entry=current();
        if (entry==null || !authorizationStore.save(entry,updated,()->ownsAuthorization(previous))) return false;
        synchronized (this) {
            if (managedRequest!=request || !ownsAuthorization(previous)) return false;
            credential=updated;
            dashboard=null;
            managedRequest=null;
            notice="登录授权已在本机加密保存。";
            if (!finishReleasedView()) {
                if (updated.expires>System.currentTimeMillis()) refreshDashboard(false);
                else managedStatus("官方暂未签发可用的访问令牌，请稍后刷新。");
            }
            return true;
        }
    }

    private synchronized void managedStatus(String message) {
        if(closed) return;
        dashboardNotice=message;
        notifyChange();
    }

    private synchronized void managedFailed(AccountDashboard.Request request,OAuthLogin.Credential selected,String message) {
        if(managedRequest!=request) return;
        managedRequest=null;
        if(finishReleasedView()) return;
        if(ownsAuthorization(selected) && message!=null) managedStatus(message);
    }

    private synchronized void clearRejectedAuthorization(AccountDashboard.Request request,OAuthLogin.Credential selected) {
        if(managedRequest!=request || !ownsAuthorization(selected)) return;
        removeAuthorization(null,"保存的授权已失效，请重新登录。");
    }

    synchronized void logout(Consumer<Boolean> completed) { removeAuthorization(completed,"已退出应用内登录。"); }

    private void removeAuthorization(Consumer<Boolean> completed,String message) {
        if(authorizationStore==null) {
            end(message);
            if(completed!=null) completed.accept(true);
            return;
        }
        // Queue deletion before allowing another Activity to try restoring this record.
        authorizationStore.run(()->{
            boolean removed=false;
            try { authorizationStore.remove(recordId); removed=true; }
            catch(Exception ignored) { /* Only a fixed failure reaches the UI. */ }
            boolean success=removed;
            new android.os.Handler(android.os.Looper.getMainLooper()).post(()->{
                if (!success) {
                    endNotice.authorizationRemovalFailed=true;
                    endNotice.text="无法清除本机保存的授权，请重试退出登录。";
                }
                if(completed!=null) completed.accept(success);
            });
        });
        end(message);
    }

    synchronized void resetDashboard(AccountDashboard.Snapshot offered) {
        expireIfInvalid();
        long now=System.currentTimeMillis();
        OAuthLogin.Credential selected=credential;
        if (selected==null || !canResetDashboard(offered,now)) return;
        startRedemption(selected,new ResetIntent(UUID.randomUUID().toString(),offered.creditId(now)),false);
    }

    synchronized void retryResetDashboard() {
        expireIfInvalid();
        OAuthLogin.Credential selected=credential;
        if (selected==null || !canRetryReset()) {
            return;
        }
        startRedemption(selected,unresolvedReset,true);
    }

    private void startRedemption(OAuthLogin.Credential selected, ResetIntent intent, boolean replay) {
        AccountDashboard.Request request=new AccountDashboard.Request(()->ownsCredential(selected));
        dashboardRequest=request;
        dashboardNotice=replay?"正在核对上一次重置…":"正在核对可用重置卡…";
        notifyChange();
        new Thread(()->redeemDashboard(request,selected,intent,replay),"account-reset-credit").start();
    }

    private void redeemDashboard(AccountDashboard.Request request, OAuthLogin.Credential selected, ResetIntent intent, boolean replay) {
        String message="无法确认重置卡可用，请刷新后再试。";
        boolean submitted=false;
        boolean ambiguous=false;
        AccountDashboard.Snapshot currentDashboard=null;
        try {
            if (replay || stillEligible(selected,request,intent)) {
                submitted=true;
                AccountDashboard.Redemption outcome=AccountDashboard.redeem(selected,intent.requestId(),intent.creditId(),request);
                message=switch (outcome) {
                    case RESET -> "已使用一张重置卡。";
                    case NOTHING_TO_RESET -> "当前没有符合重置条件的用量。";
                    case NO_CREDIT -> "官方服务返回无可用重置卡。";
                    case ALREADY_REDEEMED -> "官方服务确认本次重置已经完成。";
                };
            }
        } catch (CancellationException ignored) {
            publishDashboard(request,selected,null,"");
            return;
        } catch (Exception ignored) {
            if (submitted) {
                message=RESET_UNCONFIRMED;
                ambiguous=true;
            }
        }
        try { currentDashboard=AccountDashboard.read(selected,request); }
        catch (CancellationException ignored) { }
        catch (Exception ignored) { message+=" 账号信息刷新失败。"; }
        synchronized (this) {
            if (dashboardRequest==request && ownsCredential(selected)) {
                if (ambiguous) unresolvedReset=intent;
                else if (submitted) unresolvedReset=null;
            }
            publishDashboard(request,selected,currentDashboard,message);
        }
    }

    private static boolean stillEligible(OAuthLogin.Credential selected, AccountDashboard.Request request, ResetIntent intent) {
        AccountDashboard.Snapshot eligibility=AccountDashboard.readResetEligibility(selected,request);
        long now=System.currentTimeMillis();
        return eligibility.canRedeem(now) && (intent.creditId()==null || eligibility.credits().stream().anyMatch(credit->
                intent.creditId().equals(credit.id()) && (credit.expiresAt()==null || credit.expiresAt()>now)));
    }

    private synchronized void publishDashboard(AccountDashboard.Request request, OAuthLogin.Credential selected,
                                                 AccountDashboard.Snapshot result, String message) {
        if (dashboardRequest!=request) return;
        dashboardRequest=null;
        if (!ownsCredential(selected)) return;
        dashboard=result;
        dashboardNotice=message;
        notifyChange();
    }
    synchronized ExportRequest beginExport(boolean sub2api){
        expireIfInvalid();
        if(closed || credential==null || !credential.canExportAt(System.currentTimeMillis()) || export!=null || managingAuthorization()) return null;
        export=new ExportRequest(sub2api);
        return export;
    }
    synchronized void finishExport(ExportRequest request, String message){
        if(export!=request) return;
        export=null;
        if(message!=null) notice=message;
        notifyChange();
    }
    synchronized void acceptExportResult(int code, Uri destination, ContentResolver resolver){
        ExportRequest request=export;
        if(request==null || request.code!=code || request.writing) return;
        if(destination==null){finishExport(request,null);return;}
        expireIfInvalid();
        if(closed) return;
        request.writing=true;
        new Thread(()->writeExport(request,destination,resolver),"login-export").start();
    }
    private synchronized boolean canWrite(ExportRequest request){
        expireIfInvalid();
        return export==request && credential!=null && credential.canExportAt(System.currentTimeMillis());
    }
    private void writeExport(ExportRequest request, Uri destination, ContentResolver resolver){
        String message="文件写入失败或登录结果失效，请重试。";
        byte[] bytes=null;
        try{
            if(!canWrite(request)) return;
            // Opening or writing a provider document can block while the Activity is being recreated.
            try(OutputStream output=resolver.openOutputStream(destination,"wt")){
                if(output==null) throw new IOException();
                synchronized(this){
                    if(!canWrite(request)) return;
                    bytes=credential.export(request.sub2api).getBytes(StandardCharsets.UTF_8);
                }
                output.write(bytes);
            }
            message=(request.sub2api?"sub2api":"CPA")+" 文件已生成，可继续生成另一种格式。";
        }catch(Exception ignored){
            // Provider messages can include private paths. Show the fixed write error.
        }finally{
            if(bytes!=null) java.util.Arrays.fill(bytes,(byte)0);
            finishExport(request,message);
        }
    }
    void startServer()throws IOException {
        server=new ServerSocket();server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"),login.port()),4);server.setSoTimeout(1000);
        new Thread(()->{
            while(!closed&&current()!=null){
                try(Socket socket=server.accept()){
                    socket.setSoTimeout(2000);
                    String address=callbackAddress(new BufferedInputStream(socket.getInputStream()),login.port());
                    String callback=address==null?"":address;
                    boolean valid=login.isDenial(callback);try{login.validateCallback(callback);valid=true;}catch(IllegalArgumentException e){/* A verified denial is delivered to the UI too. */}
                    byte[] body=(valid?"<!doctype html><meta charset=utf-8><title>账号验证管家</title>已收到回调，请回到账号验证管家查看结果。":"Invalid or expired callback.").getBytes(StandardCharsets.UTF_8);
                    String header="HTTP/1.1 "+(valid?"200 OK":"400 Bad Request")+"\r\nContent-Type: text/html; charset=utf-8\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nContent-Security-Policy: default-src 'none'\r\nConnection: close\r\nContent-Length: "+body.length+"\r\n\r\n";
                    socket.getOutputStream().write(header.getBytes(StandardCharsets.US_ASCII));socket.getOutputStream().write(body);if(valid)complete(callback);
                }catch(IOException ignored){if(closed||server.isClosed())break;}
            }
            stopServer();
        },"login-callback").start();
    }
    static String callbackAddress(InputStream input,int port)throws IOException {
        long deadline=SystemClock.elapsedRealtime()+2000;
        ByteArrayOutputStream line=new ByteArrayOutputStream();
        int tail=0;
        boolean firstLine=true;
        for(int count=0;count<16384&&SystemClock.elapsedRealtime()<deadline;count++){
            int value=input.read();
            if(value<0)return null;
            tail=(tail<<8)|value;
            if(firstLine){
                if((tail&0xffff)==0x0d0a)firstLine=false;
                else line.write(value);
            }
            if(tail==0x0d0a0d0a){
                String requestLine=line.toString(StandardCharsets.US_ASCII.name());
                String[] request=requestLine.substring(0,requestLine.length()-1).split(" ");
                if(request.length==3&&request[0].equals("GET")&&request[1].startsWith("/")&&!request[1].startsWith("//")
                        &&(request[2].equals("HTTP/1.1")||request[2].equals("HTTP/1.0"))){
                    return "http://localhost:"+port+request[1];
                }
                return null;
            }
        }
        return null;
    }
    synchronized void complete(String address){
        if(current()==null||credential!=null)return;
        try{login.validateCallback(address);}catch(IllegalArgumentException e){
            if(login.isDenial(address)) end(e.getMessage());
            else { notice=e.getMessage(); notifyChange(); }
            return;
        }
        if(!exchanging.compareAndSet(false,true))return;notice="正在向官方授权服务交换凭据…";notifyChange();
        new Thread(()->{
            try{
                OAuthLogin.Credential c=login.exchange(address);
                HistoryEntry entry=current();
                boolean saved=false;
                if (authorizationStore!=null && entry!=null && ManagedOpenAi.canPersist(c)) {
                    try { saved=authorizationStore.save(entry,c,()->current()!=null); }
                    catch (Exception ignored) { /* The verified credential remains usable in memory. */ }
                }
                synchronized(LoginFlow.this){
                    if(current()!=null){
                        remembered=saved;
                        credential=c;
                        notice="登录成功："+c.displayIdentity()+(saved?"。已在本机加密保存登录。"
                                :authorizationStore!=null?"。本次授权暂存，无法保存持续登录。"
                                :"。可分别生成 CPA 和 sub2api 文件。");
                        refreshDashboard();
                    }
                }
            }
            catch(IllegalArgumentException e){notice=e.getMessage()+" 请重新开始登录。";}
            catch(Exception e){notice="授权交换失败，请检查网络后重新开始登录。";}
            finally{exchanging.set(false);stopServer();notifyChange();}
        },"login-exchange").start();
    }
    private void stopServer(){try{if(server!=null)server.close();}catch(IOException ignored){}}
    private synchronized void end(String reason){
        if (closed) return;
        endNotice.text=reason;
        closed=true;
        credential=null;
        AccountDashboard.Request request=dashboardRequest;
        AccountDashboard.Request authorization=managedRequest;
        dashboardRequest=null;
        managedRequest=null;
        dashboard=null;
        dashboardNotice="";
        unresolvedReset=null;
        if (request!=null) request.cancel();
        if (authorization!=null) authorization.cancel();
        export=null;
        Listener previous=listener;
        listener=null;
        expiry.removeCallbacks(checkExpiry);
        stopServer();
        if(active==this)active=null;
        if(reason!=null && previous!=null)previous.updated();
    }
    @Override public void close(){end(null);}
}
