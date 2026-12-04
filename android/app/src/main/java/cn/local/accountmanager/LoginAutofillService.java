package cn.local.accountmanager;

import android.app.*;
import android.app.assist.AssistStructure;
import android.content.*;
import android.content.pm.*;
import android.net.Uri;
import android.os.*;
import android.service.autofill.*;
import android.util.Base64;
import android.view.ViewStructure.HtmlInfo;
import android.view.autofill.*;
import android.widget.RemoteViews;
import cn.local.accountmanager.core.HistoryEntry;
import cn.local.accountmanager.core.OAuthLogin;
import java.net.URI;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.Pattern;

/** Suggestions exist only during a user-started login, for a signed browser and official HTTPS host. */
public final class LoginAutofillService extends AutofillService {
    // Older releases can keep the filled Dataset in the browser's autofill session.
    static final int MIN_AUTOFILL_API = Build.VERSION_CODES.S;
    private static final Pattern AUTHENTICATOR_LABEL=Pattern.compile("authenticator|authentication app|身份验证器|身份验证应用|验证器");
    private static final Pattern REMOTE_CODE_LABEL=Pattern.compile(
            "e-?mail[^\n]{0,30}code|code[^\n]{0,30}e-?mail|\\bsms\\b|text message|phone[^\n]{0,35}code|code[^\n]{0,35}phone"
                    + "|邮箱验证码|邮件验证码|郵件驗證碼|電子郵件|短信|簡訊|短訊|手机验证码|手機驗證碼");
    // SHA-512 certificate pins from Microsoft's Android MSAL browser safelist.
    private static final Map<String,List<String>> PINS=new LinkedHashMap<>();
    static {
        PINS.put("com.android.chrome",Collections.singletonList("7fmduHKTdHHrlMvldlEqAIlSfii1tl35bxj1OXN5Ve8c4lU6URVu4xtSHc3BVZxS6WWJnxMDhIfQN0N0K2NDJg=="));
        PINS.put("com.microsoft.emmx",Arrays.asList("Ivy-Rk6ztai_IudfbyUrSHugzRqAtHWslFvHT0PTvLMsEKLUIgv7ZZbVxygWy_M5mOPpfjZrd3vOx3t-cA6fVQ==","KxJRZ8RFW-6BQa-e4xNE7UmeGU6BWIR_6dzgaAOQWh0rWVENxsXU5TjnWuTR9GqOFbCKMilXKIu7as6VJRjuSw=="));
    }
    @SuppressWarnings("deprecation") static boolean trusted(Context context,String name){
        if(!PINS.containsKey(name))return false;
        try{
            PackageInfo info=context.getPackageManager().getPackageInfo(name,Build.VERSION.SDK_INT>=28?PackageManager.GET_SIGNING_CERTIFICATES:PackageManager.GET_SIGNATURES);
            android.content.pm.Signature[] signatures=Build.VERSION.SDK_INT>=28?(info.signingInfo.hasMultipleSigners()?info.signingInfo.getApkContentsSigners():info.signingInfo.getSigningCertificateHistory()):info.signatures;
            if(signatures==null||signatures.length==0)return false;
            // A multiple-signer APK must have every signer recognized.
            boolean found=false;for(android.content.pm.Signature signature:signatures){String hash=Base64.encodeToString(MessageDigest.getInstance("SHA-512").digest(signature.toByteArray()),Base64.URL_SAFE|Base64.NO_WRAP);boolean match=PINS.get(name).contains(hash);if(Build.VERSION.SDK_INT>=28&&info.signingInfo.hasMultipleSigners()&&!match)return false;found|=match;}return found;
        }catch(Exception e){return false;}
    }
    static String browser(Context context){for(String name:PINS.keySet())if(trusted(context,name))return name;return null;}
    record Fields(ArrayList<AutofillId> ids,ArrayList<String> roles) {}
    @Override public void onFillRequest(FillRequest request,CancellationSignal cancellation,FillCallback callback){
        LoginFlow flow=LoginFlow.active;
        if(Build.VERSION.SDK_INT<MIN_AUTOFILL_API||cancellation.isCanceled()||flow==null||!flow.autofill||flow.exchanging.get()||flow.credential!=null||request.getFillContexts().isEmpty()){callback.onSuccess(null);return;}
        cn.local.accountmanager.core.HistoryEntry selected=flow.current();if(selected==null){callback.onSuccess(null);return;}
        AssistStructure structure=request.getFillContexts().get(request.getFillContexts().size()-1).getStructure();
        if(structure.getActivityComponent()==null||!trusted(this,structure.getActivityComponent().getPackageName())){callback.onSuccess(null);return;}
        Fields fields=fieldsForRecord(structure,flow.login.provider,selected);
        if(fields.ids().isEmpty()||cancellation.isCanceled()||flow.current()==null){callback.onSuccess(null);return;}
        RemoteViews presentation=new RemoteViews(getPackageName(),android.R.layout.simple_list_item_1);presentation.setTextViewText(android.R.id.text1,"填入此次选择的历史账号");
        PendingIntent pending=authentication(this,flow.login.state,fields.ids(),fields.roles());
        Dataset.Builder dataset=new Dataset.Builder(presentation);for(AutofillId id:fields.ids())dataset.setValue(id,null);
        dataset.setAuthentication(pending.getIntentSender());
        callback.onSuccess(new FillResponse.Builder().addDataset(dataset.build()).build());
    }
    static Fields fieldsForRecord(AssistStructure structure,OAuthLogin.Provider provider,HistoryEntry selected){
        Fields fields=fields(structure,provider,selected.hasOtp()?selected.otp.digits:0);
        for(int index=fields.roles().size()-1;index>=0;index--){
            String role=fields.roles().get(index);
            if((role.equals("account")&&selected.account.isEmpty())||(role.equals("password")&&selected.password.isEmpty())){
                fields.roles().remove(index);fields.ids().remove(index);
            }
        }
        return fields;
    }
    static Fields fields(AssistStructure structure,OAuthLogin.Provider provider,int digits){
        ArrayList<AutofillId> ids=new ArrayList<>();ArrayList<String> roles=new ArrayList<>();
        boolean totp=false;
        if(digits>0){
            StringBuilder labels=new StringBuilder();for(int i=0;i<structure.getWindowNodeCount();i++)labels(structure.getWindowNodeAt(i).getRootViewNode(),provider,null,labels,0);
            totp=isAuthenticatorPrompt(labels.toString());
        }
        for(int i=0;i<structure.getWindowNodeCount();i++)scan(structure.getWindowNodeAt(i).getRootViewNode(),provider,null,totp,ids,roles,0);
        int single=Collections.frequency(roles,"otp-single"),whole=Collections.frequency(roles,"otp");
        if(single>0){int digit=0;for(int i=roles.size()-1;i>=0;i--)if(roles.get(i).equals("otp-single")){if(whole==0&&single==digits)roles.set(i,"otp:"+(single-1-digit++));else{roles.remove(i);ids.remove(i);}}}
        return new Fields(ids,roles);
    }
    static PendingIntent authentication(Context context,String state,ArrayList<AutofillId> ids,ArrayList<String> roles){
        // Android adds its AssistStructure at launch. Each suggestion owns its own field list.
        Intent auth=new Intent(context,LoginFillActivity.class).putExtra("state",state)
                .putParcelableArrayListExtra("ids",ids).putStringArrayListExtra("roles",roles);
        auth.setData(Uri.parse("avm-login://fill/"+UUID.randomUUID()));
        return PendingIntent.getActivity(context,0,auth,PendingIntent.FLAG_MUTABLE);
    }
    private static void labels(AssistStructure.ViewNode node,OAuthLogin.Provider provider,String inherited,StringBuilder labels,int depth){
        if(depth>100||labels.length()>50000)return;String origin=inherited;
        if(node.getWebDomain()!=null)origin=Build.VERSION.SDK_INT>=28&&node.getWebScheme()!=null?node.getWebScheme()+"://"+node.getWebDomain():null;
        try{
            if(origin!=null&&OAuthLogin.allowsFill(provider,URI.create(origin))&&node.getVisibility()==android.view.View.VISIBLE){
                if(node.getAutofillType()!=android.view.View.AUTOFILL_TYPE_TEXT&&node.getText()!=null)labels.append('\n').append(node.getText());
                // Chromium virtual form nodes provide field labels and hints even without page text.
                if(node.getHint()!=null)labels.append('\n').append(node.getHint());
                HtmlInfo html=node.getHtmlInfo();
                if(html!=null&&html.getAttributes()!=null)for(android.util.Pair<String,String> attr:html.getAttributes()){
                    if(attr.second!=null&&("label".equals(attr.first)||"placeholder".equals(attr.first)))labels.append('\n').append(attr.second);
                }
            }
        }catch(IllegalArgumentException ignored){}
        for(int i=0;i<node.getChildCount();i++)labels(node.getChildAt(i),provider,origin,labels,depth+1);
    }
    static boolean isAuthenticatorPrompt(String labels){
        String text=labels.toLowerCase(Locale.ROOT);
        return AUTHENTICATOR_LABEL.matcher(text).find()&&!REMOTE_CODE_LABEL.matcher(text).find();
    }
    private static void scan(AssistStructure.ViewNode node,OAuthLogin.Provider provider,String inherited,boolean otpContext,ArrayList<AutofillId> ids,ArrayList<String> roles,int depth){
        if(depth>100||ids.size()>=30)return;
        String domain=node.getWebDomain(),scheme=Build.VERSION.SDK_INT>=28?node.getWebScheme():null;String origin=inherited;
        if(domain!=null)origin=(scheme==null?"":scheme)+"://"+domain;
        if(domain!=null&&scheme==null)origin=null; // Never guess HTTPS for compatibility structures.
        boolean allowed=false;try{allowed=origin!=null&&OAuthLogin.allowsFill(provider,URI.create(origin));}catch(IllegalArgumentException ignored){}
        if(allowed&&node.getVisibility()==android.view.View.VISIBLE&&node.getAutofillId()!=null&&node.getAutofillType()==android.view.View.AUTOFILL_TYPE_TEXT){
            Map<String,String> attrs=new HashMap<>();HtmlInfo html=node.getHtmlInfo();if(html!=null&&html.getAttributes()!=null)for(android.util.Pair<String,String> a:html.getAttributes())attrs.put(a.first.toLowerCase(Locale.ROOT),a.second==null?"":a.second.toLowerCase(Locale.ROOT));
            String hints=String.join(" ",node.getAutofillHints()==null?new String[0]:node.getAutofillHints()).toLowerCase(Locale.ROOT);
            String role=role(attrs,hints,otpContext);
            if(!role.isEmpty()){ids.add(node.getAutofillId());roles.add(role);}
        }
        // Domain changes on iframe nodes establish a new origin, so cross-origin
        // children cannot inherit permission from the top page.
        for(int i=0;i<node.getChildCount();i++)scan(node.getChildAt(i),provider,origin,otpContext,ids,roles,depth+1);
    }
    static String role(Map<String,String> attrs,String hints,boolean totp){
        String autocomplete=attrs.getOrDefault("autocomplete","");
        String name=attrs.getOrDefault("name","")+" "+attrs.getOrDefault("id","");
        String type=attrs.getOrDefault("type","");
        boolean single=attrs.getOrDefault("maxlength","").equals("1");
        if(single||autocomplete.contains("one-time-code")||name.matches(".*(totp|otp|code).*")||hints.contains("otp")||hints.contains("one-time-code")){
            String label=name+" "+hints+" "+attrs.getOrDefault("label","")+" "+attrs.getOrDefault("placeholder","");
            boolean remote=name.contains("sms")||name.matches(".*(?:phone|text)[_-]?code.*")
                    ||REMOTE_CODE_LABEL.matcher(label).find();
            return totp&&!remote?(single?"otp-single":"otp"):"";
        }
        if(!autocomplete.contains("new-password")&&!hints.contains("newpassword")&&!hints.contains("new-password")&&(type.equals("password")||hints.contains("password")))return "password";
        if(type.equals("email")||autocomplete.equals("username")||autocomplete.equals("email")||hints.contains("email")||hints.contains("username"))return "account";
        return "";
    }
    @Override public void onSaveRequest(SaveRequest request,SaveCallback callback){callback.onSuccess();}
}
