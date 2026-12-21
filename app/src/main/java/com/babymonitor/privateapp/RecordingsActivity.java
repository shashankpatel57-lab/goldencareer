package com.babymonitor.privateapp;
import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.*;

public final class RecordingsActivity extends Activity {
    private LinearLayout list;
    @Override public void onCreate(Bundle b){
        super.onCreate(b);getWindow().setStatusBarColor(Ui.BG);getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        ScrollView scroll=new ScrollView(this);scroll.setBackgroundColor(Ui.BG);
        LinearLayout root=Ui.vertical(this);root.setPadding(Ui.dp(this,18),Ui.dp(this,18),Ui.dp(this,18),Ui.dp(this,28));scroll.addView(root);
        Button back=Ui.button(this,"‹  Parent Unit",false);back.setOnClickListener(v->finish());root.addView(back,new LinearLayout.LayoutParams(-1,Ui.dp(this,46)));
        TextView title=Ui.title(this,"Saved recordings",25);title.setPadding(0,Ui.dp(this,16),0,Ui.dp(this,8));root.addView(title);
        root.addView(Ui.text(this,"Private to this phone unless you share a file. Tap Play to review.",13,Ui.MUTED));
        list=Ui.vertical(this);root.addView(list);setContentView(scroll);
    }
    @Override public void onResume(){super.onResume();refresh();}
    private void refresh(){
        list.removeAllViews();File[] files;
        try{files=NurseryRecorder.directory(this).listFiles((d,n)->n.endsWith(".mp4")||n.endsWith(".m4a"));}catch(Exception e){files=null;}
        if(files==null||files.length==0){TextView empty=Ui.text(this,"No saved recordings yet. Start one on Parent Unit.",15,Ui.MUTED);empty.setPadding(0,Ui.dp(this,24),0,0);list.addView(empty);return;}
        Arrays.sort(files,Comparator.comparingLong(File::lastModified).reversed());
        for(File file:files){
            LinearLayout card=Ui.card(this);String name=file.getName();String type=name.contains("_both_")?"Audio + video":name.endsWith(".m4a")?"Audio only":"Video only";
            card.addView(Ui.title(this,type,17));
            String date=new SimpleDateFormat("dd MMM yyyy • HH:mm:ss",Locale.getDefault()).format(new Date(file.lastModified()));
            card.addView(Ui.text(this,date+"  •  "+String.format(Locale.US,"%.1f MB",file.length()/1048576.0),12,Ui.MUTED));
            LinearLayout actions=Ui.horizontal(this);
            Button play=Ui.button(this,"Play",true),share=Ui.button(this,"Share",false),delete=Ui.button(this,"Delete",false);delete.setTextColor(Ui.DANGER);
            play.setOnClickListener(v->open(file,false));share.setOnClickListener(v->open(file,true));
            delete.setOnClickListener(v->new AlertDialog.Builder(this).setTitle("Delete recording?").setMessage("This removes the saved file from this phone.").setNegativeButton("Cancel",null).setPositiveButton("Delete",(di,w)->{if(!file.delete())Toast.makeText(this,"Unable to delete file",Toast.LENGTH_SHORT).show();refresh();}).show());
            for(Button button:new Button[]{play,share,delete}){LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,Ui.dp(this,46),1);p.rightMargin=Ui.dp(this,4);actions.addView(button,p);}card.addView(actions);
            LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.topMargin=Ui.dp(this,12);list.addView(card,p);
        }
    }
    private void open(File f,boolean share){
        Uri uri=RecordingProvider.uri(f);String mime=f.getName().endsWith(".m4a")?"audio/mp4":"video/mp4";
        Intent i=share?new Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM,uri):new Intent(Intent.ACTION_VIEW).setDataAndType(uri,mime);
        i.setClipData(ClipData.newRawUri("Recording",uri));i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try{startActivity(Intent.createChooser(i,share?"Share recording":"Play recording"));}catch(ActivityNotFoundException e){Toast.makeText(this,"No compatible app found",Toast.LENGTH_LONG).show();}
    }
}
