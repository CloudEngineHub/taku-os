package org.agentos.memory;

import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import java.util.ArrayList;
import org.json.JSONObject;
import static org.agentos.memory.MemoryUi.*;

/** The same versioned policy is consumed by this screen and trusted controls. */
final class DecisionPage {
    private final MemoryActivity a;
    private final MemoryUi ui;
    private final PersonalDecisions policy;

    DecisionPage(MemoryActivity a){
        this.a=a;
        ui=a.ui;
        policy=a.store.personal;
    }

    private String s(int id,Object... args){return a.s(id,args);}

    void show(LinearLayout root){
        a.add(root,ui.text(s(R.string.decision_intro),14,MUTED),2,12);
        root.post(()->{
            if(a.body!=root || a.isDestroyed())return;
            a.async(()->policy.list(null),snapshot->{
                if(a.body==root && root.isAttachedToWindow())render(root,snapshot);
            });
        });
    }

    private int reason(String code){
        return switch(code){
            case "legacy" -> R.string.decision_legacy;
            case "off" -> R.string.decision_off;
            case "ready" -> R.string.decision_ready;
            case "notification_access" -> R.string.decision_access;
            case "home_unavailable" -> R.string.invitation_cards_update;
            case "not_candidate" -> R.string.decision_not_candidate;
            case "no_plan" -> R.string.decision_no_plan;
            case "ai_paused" -> R.string.decision_ai_paused;
            case "quota" -> R.string.decision_quota;
            case "pending" -> R.string.decision_pending;
            case "conflict" -> R.string.decision_hit;
            case "no_overlap" -> R.string.decision_clear;
            case "cancelled" -> R.string.decision_cancelled;
            case "other_person" -> R.string.decision_other;
            case "unrelated" -> R.string.decision_unrelated;
            case "ambiguous","invalid_result" -> R.string.decision_ambiguous;
            case "expired","withdrawn","superseded" -> R.string.conflict_stale;
            case "model_route" -> R.string.decision_model_route;
            case "runtime_changed" -> R.string.decision_runtime_changed;
            case "model_unavailable" -> R.string.decision_model_unavailable;
            case "source_unavailable" -> R.string.decision_source_unavailable;
            case "isolation_unavailable" -> R.string.decision_isolation_unavailable;
            case "queue_full" -> R.string.decision_queue;
            case "timeout" -> R.string.decision_timeout;
            default -> R.string.decision_failed;
        };
    }

    private void render(LinearLayout root,JSONObject snapshot){
        var status=snapshot.optJSONObject("policy");
        String preset=status.optString("preset"),app=status.optString("source");
        boolean on=preset.equals("home") || preset.equals("review");
        LinearLayout summary=a.card(root);
        String title=on?s(preset.equals("home")?R.string.decision_home:R.string.decision_review):s(R.string.decision_inactive);
        summary.addView(ui.bold(title,19,INK));
        int policyState="pending".equals(status.optString("state"))?R.string.decision_connecting:reason(status.optString("state"));
        a.add(summary,ui.text(s(policyState),14,
                "ready".equals(status.optString("state"))?GREEN:MUTED),6,12);
        if(!app.isEmpty())a.add(summary,ui.text(a.source(app)+"  ·  "+status.optString("runtime")+" / "+status.optString("provider"),13,MUTED),0,10);
        if(!status.optBoolean("notificationAccess")){
            a.settingRow(summary,s(R.string.decision_access),s(R.string.decision_access_help),
                    ()->a.startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
        }
        if("no_plan".equals(status.optString("state"))){
            a.settingRow(summary,s(R.string.plan_add),s(R.string.decision_plan_help),a::addPlan);
            a.settingRow(summary,s(R.string.explicit_title),s(R.string.explicit_entry),()->{a.screen="explicit";a.render();});
        }
        a.add(summary,ui.action(s(on?R.string.decision_change:R.string.decision_setup),true,()->choose(status)),4,0);
        if(!on || !"ready".equals(status.optString("state"))){
            a.add(summary,ui.action(s(R.string.decision_preview),false,()->a.async(PersonalDecisions::preview,result->
                new AlertDialog.Builder(a).setTitle(R.string.decision_preview)
                    .setMessage(s(R.string.decision_example,result.optInt("overlapMinutes")))
                    .setPositiveButton(android.R.string.ok,null).show())),8,0);
        }
        if(on)a.add(summary,ui.action(s(R.string.decision_disable),false,()->new AlertDialog.Builder(a)
                .setTitle(R.string.decision_disable).setMessage(R.string.decision_stop_help)
                .setNegativeButton(R.string.cancel,null).setPositiveButton(R.string.decision_disable,
                        (d,w)->save(status,"off","",new JSONObject(),0)).show()),10,0);
        LinearLayout meter=a.card(root);
        meter.addView(ui.bold(s(R.string.decision_meter,status.optInt("used"),status.optInt("dailyLimit")),16,INK));
        a.add(meter,ui.text(s(R.string.decision_meter_help,status.optInt("meteredCalls"),status.optLong("reportedTokens")),13,MUTED),8,0);
        a.add(root,a.label(s(R.string.decision_recent)),6,9);
        var rows=snapshot.optJSONArray("items");
        if(rows.length()==0)a.add(root,ui.text(s(R.string.decision_empty),14,MUTED),0,12);
        for(int i=0;i<rows.length();i++){
            var event=rows.optJSONObject(i);
            LinearLayout line=a.card(root);
            String channel=s(switch(event.optString("channel")){
                case "home_eligible" -> R.string.decision_eligible;
                case "ignored" -> R.string.decision_ignored;
                case "ordinary" -> R.string.decision_ordinary;
                default -> R.string.decision_silent;
            });
            line.addView(ui.text(a.time(event.optLong("observedAt"))+"  ·  "+channel,12,MUTED));
            String state=event.optString("state");
            int label=event.optBoolean("startOnly") && "conflict".equals(state)?R.string.conflict_busy_start:
                    event.optBoolean("startOnly") && "ambiguous".equals(state)?R.string.decision_missing_end:reason(state);
            a.add(line,ui.bold(s(label),16,INK),8,0);
            a.add(line,ui.text(s(R.string.decision_evidence,event.optInt("matchCount"),
                    s(event.optBoolean("modelClaimed")?R.string.decision_claimed:R.string.decision_local)),13,MUTED),6,0);
            if(event.optInt("matchCount")>0 && !"ignored".equals(event.optString("channel")))
                a.add(line,ui.action(s(R.string.conflict_view),false,()->inspect(event)),10,0);
        }
    }

    private void inspect(JSONObject event){
        a.async(()->policy.list(event),row->{
            var evidence=row.optJSONArray("evidence");
            if(evidence.length()==0){a.message(s(R.string.conflict_stale));return;}
            var first=evidence.optJSONObject(0);
            Uri uri=new Uri.Builder().scheme("taku-memory").authority("conflict")
                    .appendPath(first.optString("decisionId")).appendPath(first.optString("decisionRevision"))
                    .appendPath("detail").build();
            a.startActivity(new Intent(a,ConflictActivity.class).setData(uri));
        });
    }

    private void choose(JSONObject status){
        if(!a.notificationAccess()){
            a.startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
            return;
        }
        var packages=new ArrayList<String>();
        var names=new ArrayList<String>();
        String previous=status.optString("source");
        if(!previous.isEmpty()){packages.add(previous);names.add(a.source(previous));}
        for(var app:a.getPackageManager().queryIntentActivities(new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER),0)){
            String pkg=app.activityInfo.packageName;
            if(InvitationConflicts.supported(pkg) && !packages.contains(pkg)){
                packages.add(pkg);
                names.add(app.loadLabel(a.getPackageManager()).toString());
            }
        }
        new AlertDialog.Builder(a).setTitle(R.string.invitation_title).setItems(names.toArray(new String[0]),(d,i)->
            new AlertDialog.Builder(a).setTitle(names.get(i))
                    .setItems(new String[]{s(R.string.decision_review),s(R.string.decision_home)},(dialog,choice)->
                            runtime(status,packages.get(i),choice==0?"review":"home"))
                    .setNegativeButton(R.string.cancel,null).show()).setNegativeButton(R.string.cancel,null).show();
    }

    private void runtime(JSONObject current,String source,String preset){
        var dialog=new AlertDialog.Builder(a).setTitle(R.string.decision_runtime)
                .setMessage(R.string.decision_connecting).setNegativeButton(R.string.cancel,null).create();
        int generation=a.pageGeneration;
        Runnable poll=new Runnable(){
            String runtime;
            boolean active(){
                if(!a.currentPage(generation))dialog.dismiss();
                return dialog.isShowing();
            }
            @Override public void run(){
                if(!active())return;
                a.async(()->policy.route(runtime==null),route->{
                    if(!active())return;
                    String state=route.optString("state");
                    if(runtime!=null && route.has("runtime") && !runtime.equals(route.optString("runtime")))
                        state="runtime_changed";
                    if("pending".equals(state)){
                        runtime=route.optString("runtime");
                        a.main.postDelayed(this,500);
                        return;
                    }
                    dialog.dismiss();
                    if("ready".equals(state))confirm(current,source,preset,route);
                    else new AlertDialog.Builder(a).setTitle(R.string.decision_runtime)
                            .setMessage(reason(state)).setPositiveButton(android.R.string.ok,null).show();
                });
            }
        };
        dialog.setOnDismissListener(d->a.main.removeCallbacks(poll));
        dialog.show();
        poll.run();
    }

    private void confirm(JSONObject current,String source,String preset,JSONObject route){
        String runtime=route.optString("runtime");
        LinearLayout box=ui.col();
        box.setPadding(ui.dp(20),ui.dp(8),ui.dp(20),ui.dp(12));
        box.addView(ui.bold(a.source(source)+"  ·  "+runtime+" / "+route.optString("provider"),16,INK));
        String model=current.optString("organizeModel");
        if(model.isEmpty())model=route.optString("model");
        if(!model.isEmpty())a.add(box,ui.text(model,14,MUTED),4,0);
        a.add(box,ui.text(s(R.string.decision_consent),14,MUTED),10,8);
        var subscriptions=ui.text(s(R.string.decision_existing),13,GREEN);
        subscriptions.setOnClickListener(v->a.async(()->policy.call("decisions/subscriptions",
                new JSONObject().put("source",source)),result->subscriptions.setText(
                s(R.string.decision_overlap,result.optInt("possibleSubscriptions")))));
        subscriptions.setMinHeight(ui.dp(42));
        a.add(box,subscriptions,4,0);
        a.add(box,ui.text(s(R.string.decision_limit),14,INK),6,0);
        EditText limit=new EditText(a);
        limit.setInputType(InputType.TYPE_CLASS_NUMBER);
        limit.setText(Integer.toString(current.optInt("dailyLimit")));
        limit.setContentDescription(s(R.string.decision_limit));
        box.addView(limit);
        ScrollView scroll=new ScrollView(a);
        scroll.addView(box);
        var dialog=new AlertDialog.Builder(a).setTitle(preset.equals("home")?R.string.decision_home:R.string.decision_review)
                .setView(scroll).setNegativeButton(R.string.cancel,null).setPositiveButton(R.string.enable,null).create();
        dialog.setOnShowListener(e->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            int count;
            try{count=Integer.parseInt(limit.getText().toString());}catch(NumberFormatException invalid){count=0;}
            if(count<1 || count>100){limit.setError(s(R.string.decision_limit));return;}
            dialog.dismiss();
            save(current,preset,source,route,count);
        }));
        dialog.show();
    }

    private void save(JSONObject current,String preset,String source,JSONObject route,int limit){
        a.async(()->policy.update(new JSONObject().put("revision",current.getLong("revision"))
                .put("preset",preset).put("source",source).put("runtime",route.optString("runtime"))
                .put("routeVersion",route.optString("routeVersion"))
                .put("allowModel",!"off".equals(preset)).put("dailyLimit",limit)),updated->a.render());
    }
}
