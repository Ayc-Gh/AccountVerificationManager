package cn.local.accountmanager;

import android.app.*;
import android.app.assist.AssistStructure;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.service.autofill.Dataset;
import android.view.autofill.*;
import android.widget.RemoteViews;
import cn.local.accountmanager.core.HistoryEntry;
import java.util.ArrayList;

/** Revalidate the record and calculate TOTP at selection time, not suggestion time. */
public final class LoginFillActivity extends Activity {
    @SuppressWarnings("deprecation") @Override public void onCreate(Bundle saved){
        super.onCreate(saved);PrivacyProtection.apply(this);setResult(RESULT_CANCELED);
        try{
            if(Build.VERSION.SDK_INT<Build.VERSION_CODES.S){finish();return;}
            LoginFlow flow=LoginFlow.active;String state=getIntent().getStringExtra("state");
            HistoryEntry entry=flow==null?null:flow.current();
            if(entry==null||!flow.autofill||flow.exchanging.get()||flow.credential!=null||!flow.login.state.equals(state)){finish();return;}
            AssistStructure source=getIntent().getParcelableExtra(AutofillManager.EXTRA_ASSIST_STRUCTURE);
            if(source==null||source.getActivityComponent()==null
                    ||!LoginAutofillService.trusted(this,source.getActivityComponent().getPackageName())){finish();return;}
            ArrayList<AutofillId> ids=getIntent().getParcelableArrayListExtra("ids");ArrayList<String> roles=getIntent().getStringArrayListExtra("roles");
            if(ids==null||roles==null||ids.size()!=roles.size()||ids.isEmpty()||ids.size()>30){finish();return;}
            LoginAutofillService.Fields fields=LoginAutofillService.fieldsForRecord(source,flow.login.provider,entry);
            if(!fields.ids().equals(ids)||!fields.roles().equals(roles)||flow.current()==null){finish();return;}
            RemoteViews presentation=new RemoteViews(getPackageName(),android.R.layout.simple_list_item_1);presentation.setTextViewText(android.R.id.text1,"已选择的历史账号");Dataset.Builder result=new Dataset.Builder(presentation);
            String code=entry.hasOtp()?entry.currentCode(System.currentTimeMillis()/1000):"";
            for(int i=0;i<ids.size();i++){String role=roles.get(i);String value=switch(role){case "account"->entry.account;case "password"->entry.password;case "otp"->code;default->"";};if(role.matches("otp:[0-7]")){int index=role.charAt(4)-'0';if(index<code.length())value=code.substring(index,index+1);}if(!value.isEmpty())result.setValue(ids.get(i),AutofillValue.forText(value));}
            setResult(RESULT_OK,oneTimeResult(result.build()));
        }catch(Exception ignored){/* A stale or malformed autofill request reveals no credentials. */}
        finish();
    }
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.S)
    static Intent oneTimeResult(Dataset dataset){
        return new Intent().putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT,dataset)
                .putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT_EPHEMERAL_DATASET,true);
    }
}
