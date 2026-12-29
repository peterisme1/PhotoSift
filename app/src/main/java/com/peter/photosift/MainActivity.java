package com.peter.photosift;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.util.LruCache;
import android.util.Size;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    private static final int REQUEST_PHOTOS=10, TRASH=20, RESTORE=21;
    private static final int GREEN=0xff137a66, INK=0xff18352e, MUTED=0xff62736c, BG=0xfff4f7f5;
    final ExecutorService worker=Executors.newSingleThreadExecutor();
    final ExecutorService thumbnails=Executors.newFixedThreadPool(2);
    final LruCache<String,Bitmap> cache=new LruCache<String,Bitmap>(16*1024*1024){
        @Override protected int sizeOf(String k,Bitmap b){return b.getAllocationByteCount();}
    };
    final Set<String> selected=new HashSet<>();
    final List<Photo> photos=new ArrayList<>();
    final List<List<Photo>> exact=new ArrayList<>(),similar=new ArrayList<>();
    final List<Row> rows=new ArrayList<>();
    final Map<String,Photo> byUri=new HashMap<>();
    TextView summary,status,selectionText; Button scanButton,trashButton,restoreButton,exactSelect;
    ListView list; LinearLayout tabs; ReviewAdapter adapter;
    String tab="Exact";
    volatile boolean scanning=false;
    volatile boolean destroyed=false;
    ArrayList<Uri> pending=new ArrayList<>();
    int skipped=0;
    static final class Photo {
        Uri uri; String name,path,sha;
        long bytes,date,modified; int w,h;
        Vision.Metrics m;
        boolean screenshot,small,blur,exposure;
        double aspect(){return Math.max(1,w)/(double)Math.max(1,h);}
        double score(){return m==null?-1:m.score;}
        String reason(){
            ArrayList<String> r=new ArrayList<>();
            if(screenshot)r.add("Screenshot");
            if(blur)r.add("Possible blur");
            if(exposure)r.add("Extreme exposure");
            if(small)r.add("Low resolution");
            if(m==null)r.add("Visual analysis unavailable");
            return r.isEmpty()?"No quality flag":android.text.TextUtils.join(" • ",r);
        }
    }
    static final class Row {
        final Photo p; final String group; final boolean best;
        Row(Photo p,String group,boolean best){this.p=p;this.group=group;this.best=best;}
    }
    int dp(float n){return Math.round(n*getResources().getDisplayMetrics().density);}
    TextView label(String t,int size,int color,boolean bold){
        TextView v=new TextView(this);v.setText(t);v.setTextSize(size);v.setTextColor(color);
        if(bold)v.setTypeface(null,Typeface.BOLD);return v;
    }
    Button button(String t,Runnable r){
        Button b=new Button(this);b.setText(t);b.setAllCaps(false);b.setOnClickListener(v->r.run());return b;
    }
    LinearLayout vertical(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        if(state!=null){
            ArrayList<String> p=state.getStringArrayList("pending");
            if(p!=null)for(String s:p)pending.add(Uri.parse(s));
        }
        LinearLayout root=vertical();root.setBackgroundColor(BG);root.setPadding(dp(16),dp(10),dp(16),dp(8));
        setContentView(root);
        root.addView(label("PhotoSift",28,INK,true));
        root.addView(label("Private, on-device photo review",13,MUTED,false));
        summary=label("Scan your phone to find photos worth reviewing.",15,INK,true);
        summary.setPadding(0,dp(12),0,dp(3));root.addView(summary);
        status=label("Nothing is deleted automatically.",12,MUTED,false);root.addView(status);
        LinearLayout actions=new LinearLayout(this);
        scanButton=button("Scan photos",this::requestScan);
        restoreButton=button("Restore last batch",this::restoreLast);
        actions.addView(scanButton,new LinearLayout.LayoutParams(0,dp(48),1));
        actions.addView(restoreButton,new LinearLayout.LayoutParams(0,dp(48),1));root.addView(actions);
        HorizontalScrollView hs=new HorizontalScrollView(this);hs.setHorizontalScrollBarEnabled(false);
        tabs=new LinearLayout(this);hs.addView(tabs);root.addView(hs);
        exactSelect=button("Select exact-copy extras",this::selectExact);root.addView(exactSelect);
        list=new ListView(this);list.setDividerHeight(dp(8));list.setCacheColorHint(BG);
        adapter=new ReviewAdapter();list.setAdapter(adapter);
        root.addView(list,new LinearLayout.LayoutParams(-1,0,1));
        selectionText=label("0 selected",14,INK,true);selectionText.setPadding(0,dp(6),0,dp(4));root.addView(selectionText);
        LinearLayout foot=new LinearLayout(this);
        Button clear=button("Clear",()->{selected.clear();adapter.notifyDataSetChanged();updateSelection();});
        trashButton=button("Review → Trash",this::confirmTrash);
        foot.addView(clear,new LinearLayout.LayoutParams(0,dp(54),1));
        foot.addView(trashButton,new LinearLayout.LayoutParams(0,dp(54),2));root.addView(foot);
        refreshTabs();rebuildRows();updateSelection();
    }
    @Override protected void onSaveInstanceState(Bundle b){
        super.onSaveInstanceState(b);ArrayList<String> p=new ArrayList<>();
        for(Uri u:pending)p.add(u.toString());b.putStringArrayList("pending",p);
    }
    @Override protected void onDestroy(){destroyed=true;worker.shutdownNow();thumbnails.shutdownNow();super.onDestroy();}
    boolean fullAccess(){
        return checkSelfPermission(Build.VERSION.SDK_INT>=33?Manifest.permission.READ_MEDIA_IMAGES:Manifest.permission.READ_EXTERNAL_STORAGE)==PackageManager.PERMISSION_GRANTED;
    }
    boolean partialAccess(){
        return Build.VERSION.SDK_INT>=34 && checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)==PackageManager.PERMISSION_GRANTED;
    }
    void requestScan(){
        if(scanning)return;
        if(fullAccess() || partialAccess()){startScan();return;}
        if(Build.VERSION.SDK_INT>=34)requestPermissions(new String[]{Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED},REQUEST_PHOTOS);
        else requestPermissions(new String[]{Build.VERSION.SDK_INT>=33?Manifest.permission.READ_MEDIA_IMAGES:Manifest.permission.READ_EXTERNAL_STORAGE},REQUEST_PHOTOS);
    }
    @Override public void onRequestPermissionsResult(int r,String[] p,int[] results){
        super.onRequestPermissionsResult(r,p,results);
        if(r==REQUEST_PHOTOS){
            if(fullAccess()||partialAccess())startScan();
            else status.setText("Photo access denied. Allow photo access in Settings to scan.");
        }
    }
    void startScan(){
        if(scanning)return;scanning=true;selected.clear();photos.clear();exact.clear();similar.clear();byUri.clear();rows.clear();cache.evictAll();
        adapter.notifyDataSetChanged();scanButton.setEnabled(false);restoreButton.setEnabled(false);exactSelect.setEnabled(false);updateSelection();
        status.setText("Reading photo library… keep this app open.");summary.setText("Scanning…");
        worker.execute(()->{
            List<Photo> data=new ArrayList<>();List<List<Photo>> ex=new ArrayList<>(),sim=new ArrayList<>();int fail=0;int volumeErrors=0;
            try{
                List<String> queryErrors=new ArrayList<>();
                for(String volume:MediaStore.getExternalVolumeNames(this)){
                    if(destroyed)return;
                    try{ data.addAll(readVolume(volume)); }
                    catch(Exception e){queryErrors.add(volume+": "+e.getClass().getSimpleName()+": "+e.getMessage());}
                }
                if(data.isEmpty()){
                    try{data.addAll(readVolume(MediaStore.VOLUME_EXTERNAL));}
                    catch(Exception e){queryErrors.add("external: "+e.getClass().getSimpleName()+": "+e.getMessage());}
                }
                volumeErrors=queryErrors.size();
                final String queryDetail=String.join("\n",queryErrors);
                Map<Long,Integer> sizes=new HashMap<>();
                for(Photo p:data)if(p.bytes>0)sizes.merge(p.bytes,1,Integer::sum);
                Map<String,List<Photo>> identical=new HashMap<>();
                for(int i=0;i<data.size();i++){
                    if(destroyed||Thread.currentThread().isInterrupted())return;
                    Photo p=data.get(i);
                    try{
                        Bitmap img=ImageDecoder.decodeBitmap(ImageDecoder.createSource(getContentResolver(),p.uri),(decoder,info,src)->{
                            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                            Size sz=info.getSize();if(p.w<=0||p.h<=0){p.w=sz.getWidth();p.h=sz.getHeight();}double scale=Math.min(1,256.0/Math.max(sz.getWidth(),sz.getHeight()));
                            decoder.setTargetSize(Math.max(1,(int)(sz.getWidth()*scale)),Math.max(1,(int)(sz.getHeight()*scale)));
                        });
                        Bitmap small=Bitmap.createScaledBitmap(img,Vision.N,Vision.N,true);
                        int[] px=new int[Vision.N*Vision.N];small.getPixels(px,0,Vision.N,0,0,Vision.N,Vision.N);
                        
                        p.small=p.w>0&&p.h>0&&(long)p.w*p.h<400000;
                        p.m=Vision.measure(px,p.w,p.h);
                        p.blur=Vision.blur(p.m);p.exposure=Vision.badExposure(p.m);
                        if(small!=img)small.recycle();img.recycle();
                    }catch(Exception e){fail++;}
                    if(p.bytes>0 && sizes.getOrDefault(p.bytes,0)>1){
                        try{p.sha=sha256(p.uri);identical.computeIfAbsent(p.sha,k->new ArrayList<>()).add(p);}
                        catch(Exception e){fail++;}
                    }
                    if(i%25==0){final int done=i+1,total=data.size();runOnUiThread(()->{if(!destroyed)status.setText("Analyzed "+done+" of "+total+" photos…");});}
                }
                for(List<Photo> group:identical.values())if(group.size()>1){sortBest(group);ex.add(group);}
                ex.sort((a,b)->Long.compare(groupBytes(b),groupBytes(a)));
                // Compare each image to group anchors rather than chain unrelated photos.
                List<Photo> anchors=new ArrayList<>();List<List<Photo>> buckets=new ArrayList<>();
                Vision.Index idx=new Vision.Index();
                List<Photo> ranked=new ArrayList<>(data);sortBest(ranked);
                for(Photo p:ranked){
                    if(destroyed||Thread.currentThread().isInterrupted())return;
                    if(p.m==null||p.m.contrast<=10)continue;
                    int assigned=-1,bestDistance=9;
                    for(int k:idx.find(p.m.hash,8)){
                        Photo a=anchors.get(k);
                        if(Vision.close(a.m,p.m,a.aspect(),p.aspect())){
                            int d=Long.bitCount(a.m.hash^p.m.hash);
                            if(d<bestDistance){assigned=k;bestDistance=d;}
                        }
                    }
                    if(assigned<0){idx.add(p.m.hash,anchors.size());anchors.add(p);List<Photo> g=new ArrayList<>();g.add(p);buckets.add(g);}
                    else buckets.get(assigned).add(p);
                }
                for(List<Photo> g:buckets)if(g.size()>1){
                    String first=g.get(0).sha;boolean allExact=first!=null;
                    for(Photo p:g)if(!Objects.equals(first,p.sha))allExact=false;
                    if(!allExact)sim.add(g);
                }
                sim.sort((a,b)->Long.compare(groupBytes(b),groupBytes(a)));
                final int failures=fail,volFailures=volumeErrors;
                runOnUiThread(()->{
                    if(destroyed)return;photos.addAll(data);exact.addAll(ex);similar.addAll(sim);skipped=failures;for(Photo p:photos)byUri.put(p.uri.toString(),p);
                    scanning=false;scanButton.setEnabled(true);restoreButton.setEnabled(true);
                    summary.setText(String.format(Locale.US,"%,d photos scanned  •  %s",photos.size(),human(totalBytes(photos))));
                    status.setText((fullAccess()?"Local library":"Selected photos only")+" • "+exact.size()+" exact groups • "+similar.size()+" similar groups"+(failures>0?" • "+failures+" analysis errors":"")+(volFailures>0?" • "+volFailures+" storage query errors":""));
                    refreshTabs();rebuildRows();updateSelection();
                    if(photos.isEmpty()&&!queryDetail.isEmpty())notice("Photo library query failed",queryDetail+"\n\nCheck that PhotoSift has full Photos and videos permission.");
                });
            }catch(Exception e){runOnUiThread(()->{if(!destroyed){scanning=false;scanButton.setEnabled(true);restoreButton.setEnabled(true);summary.setText("Scan interrupted");status.setText(e.getClass().getSimpleName()+": "+e.getMessage());updateSelection();}});}
        });
    }
    List<Photo> readVolume(String volume) throws Exception {
        Uri base=MediaStore.Images.Media.getContentUri(volume);
        String[] projection={MediaStore.MediaColumns._ID,MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH,MediaStore.MediaColumns.SIZE,MediaStore.MediaColumns.WIDTH,
            MediaStore.MediaColumns.HEIGHT,MediaStore.Images.ImageColumns.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_MODIFIED,MediaStore.MediaColumns.VOLUME_NAME};
        Cursor cursor;
        try{
            cursor=getContentResolver().query(base,projection,null,null,null);
        }catch(Exception first){
            cursor=getContentResolver().query(base,null,null,null,null);
        }
        if(cursor==null)throw new IOException("MediaStore returned no cursor");
        List<Photo> result=new ArrayList<>();
        try(Cursor c=cursor){
            int id=c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID);
            while(c.moveToNext()){
                if(destroyed)break;
                Photo p=new Photo();
                String actual=textColumn(c,MediaStore.MediaColumns.VOLUME_NAME);
                Uri collection=actual.isEmpty()?base:MediaStore.Images.Media.getContentUri(actual);
                p.uri=ContentUris.withAppendedId(collection,c.getLong(id));
                p.name=textColumn(c,MediaStore.MediaColumns.DISPLAY_NAME);
                if(p.name.isEmpty())p.name="Photo "+c.getLong(id);
                p.path=textColumn(c,MediaStore.MediaColumns.RELATIVE_PATH);
                p.bytes=numberColumn(c,MediaStore.MediaColumns.SIZE);
                p.w=(int)numberColumn(c,MediaStore.MediaColumns.WIDTH);
                p.h=(int)numberColumn(c,MediaStore.MediaColumns.HEIGHT);
                p.date=numberColumn(c,MediaStore.Images.ImageColumns.DATE_TAKEN);
                p.modified=numberColumn(c,MediaStore.MediaColumns.DATE_MODIFIED);
                String n=(p.name+" "+p.path).toLowerCase(Locale.ROOT);
                p.screenshot=n.contains("screenshot")||n.contains("screen_shot")||n.contains("screen shot")||n.contains("截屏")||n.contains("截图");
                p.small=p.w>0&&p.h>0&&(long)p.w*p.h<400000;
                result.add(p);
            }
        }
        return result;
    }
    static String textColumn(Cursor c,String name){int i=c.getColumnIndex(name);return i<0||c.isNull(i)?"":c.getString(i);}
    static long numberColumn(Cursor c,String name){int i=c.getColumnIndex(name);return i<0||c.isNull(i)?0:c.getLong(i);}
    String sha256(Uri uri)throws Exception{
        MessageDigest md=MessageDigest.getInstance("SHA-256");
        try(InputStream in=getContentResolver().openInputStream(uri)){
            if(in==null)throw new IOException("Cannot open photo");
            byte[] buffer=new byte[65536];int n;
            while((n=in.read(buffer))!=-1){if(destroyed||Thread.currentThread().isInterrupted())throw new InterruptedIOException();md.update(buffer,0,n);}
        }
        byte[] d=md.digest();StringBuilder s=new StringBuilder(64);
        for(byte b:d)s.append(String.format(Locale.ROOT,"%02x",b&255));return s.toString();
    }
    static void sortBest(List<Photo> g){g.sort(Comparator.comparingDouble(Photo::score).reversed().thenComparing(Comparator.comparingLong((Photo p)->p.bytes).reversed()).thenComparing(p->p.uri.toString()));}
    static long totalBytes(Collection<Photo> g){long b=0;for(Photo p:g)b+=Math.max(0,p.bytes);return b;}
    static long groupBytes(List<Photo> g){return totalBytes(g)-Math.max(0,g.get(0).bytes);}
    static String human(long b){if(b>=1073741824L)return String.format(Locale.US,"%.2f GB",b/1073741824.0);if(b>=1048576)return String.format(Locale.US,"%.1f MB",b/1048576.0);return String.format(Locale.US,"%.0f KB",b/1024.0);}
    void refreshTabs(){
        tabs.removeAllViews();
        String[] names={"Exact","Similar","Screenshots","Quality","Large","All"};
        for(String name:names){
            int n=0;
            if(name.equals("Exact"))n=exact.size();else if(name.equals("Similar"))n=similar.size();
            else for(Photo p:photos)if(matches(p,name))n++;
            Button b=button(name+" "+n,()->{tab=name;refreshTabs();rebuildRows();});
            b.setTextColor(tab.equals(name)?GREEN:MUTED);tabs.addView(b);
        }
    }
    boolean matches(Photo p,String t){
        switch(t){case "Screenshots":return p.screenshot;case "Quality":return p.blur||p.exposure||p.small;case "Large":return p.bytes>=10*1024*1024;case "All":return true;default:return false;}
    }
    void rebuildRows(){
        rows.clear();
        if(tab.equals("Exact")||tab.equals("Similar")){
            List<List<Photo>> groups=tab.equals("Exact")?exact:similar;int i=0;
            for(List<Photo> group:groups){
                i++;for(int j=0;j<group.size();j++)rows.add(new Row(group.get(j),tab+" group "+i+" · "+group.size()+" photos",j==0));
            }
        }else{
            List<Photo> items=new ArrayList<>();for(Photo p:photos)if(matches(p,tab))items.add(p);
            if(tab.equals("Large"))items.sort(Comparator.comparingLong((Photo p)->p.bytes).reversed());
            if(tab.equals("Quality"))items.sort(Comparator.comparingDouble(Photo::score));
            for(Photo p:items)rows.add(new Row(p,"",false));
        }
        exactSelect.setVisibility(tab.equals("Exact")?View.VISIBLE:View.GONE);
        exactSelect.setEnabled(!scanning&&!exact.isEmpty());
        adapter.notifyDataSetChanged();list.setSelection(0);
    }
    void selectExact(){
        new AlertDialog.Builder(this).setTitle("Select only exact-copy extras?")
            .setMessage("SHA-256 was used to match identical file contents. One recommended file per exact group will be kept. Review the selected files before trashing.")
            .setNegativeButton("Cancel",null).setPositiveButton("Select", (d,w)->{
                for(List<Photo> g:exact){selected.remove(g.get(0).uri.toString());for(int j=1;j<g.size();j++)selected.add(g.get(j).uri.toString());}
                adapter.notifyDataSetChanged();updateSelection();
            }).show();
    }
    void updateSelection(){
        long bytes=0;for(String s:selected){Photo p=byUri.get(s);if(p!=null)bytes+=Math.max(0,p.bytes);}
        selectionText.setText(selected.size()+" selected  •  "+human(bytes)+" in files");
        trashButton.setEnabled(!scanning&&!selected.isEmpty());
        restoreButton.setEnabled(!scanning&&!getPreferences(0).getStringSet("last",Collections.emptySet()).isEmpty());
    }
    void confirmTrash(){
        if(selected.isEmpty()||scanning)return;
        for(List<Photo> g:exact)if(g.stream().allMatch(p->selected.contains(p.uri.toString()))){notice("Keep one exact copy","All copies in an exact group are selected. Deselect at least one.");return;}
        for(List<Photo> g:similar)if(g.stream().allMatch(p->selected.contains(p.uri.toString()))){notice("Keep one similar photo","All photos in a similar group are selected. Deselect at least one.");return;}
        if(selected.size()>500){notice("Review smaller batches","Select no more than 500 files per trash request.");return;}
        ArrayList<Photo> picked=new ArrayList<>();for(Photo p:photos)if(selected.contains(p.uri.toString()))picked.add(p);
        new AlertDialog.Builder(this).setTitle("Move "+picked.size()+" selected photos to Trash?")
            .setMessage(human(totalBytes(picked))+" in files. Android will ask you to approve. Trashed photos may still occupy storage and are eventually removed by your device; keep your external backup.")
            .setNegativeButton("Cancel",null).setPositiveButton("Continue",(d,w)->{
                ArrayList<Uri> uris=new ArrayList<>();
                for(Photo p:picked){
                    try(Cursor c=getContentResolver().query(p.uri,new String[]{"_size","date_modified"},null,null,null)){
                        if(c==null||!c.moveToFirst()||c.getLong(0)!=p.bytes||c.getLong(1)!=p.modified){
                            notice("Library changed","Rescan before moving any files.");return;
                        }
                    }catch(Exception e){notice("Photo unavailable","Rescan before moving any files.");return;}
                    uris.add(p.uri);
                }
                launchRequest(uris,true);
            }).show();
    }
    void launchRequest(ArrayList<Uri> uris,boolean trash){
        try{
            pending=new ArrayList<>(uris);
            PendingIntent pi=MediaStore.createTrashRequest(getContentResolver(),uris,trash);
            startIntentSenderForResult(pi.getIntentSender(),trash?TRASH:RESTORE,null,0,0,0);
        }catch(Exception e){pending.clear();notice("Android could not process request",e.getMessage());}
    }
    void restoreLast(){
        Set<String> saved=getPreferences(0).getStringSet("last",Collections.emptySet());
        if(saved.isEmpty())return;
        ArrayList<Uri> uris=new ArrayList<>();for(String s:saved)uris.add(Uri.parse(s));
        new AlertDialog.Builder(this).setTitle("Restore last batch")
            .setMessage("Ask Android to restore "+uris.size()+" photos. Expired or permanently removed items cannot be restored.")
            .setNegativeButton("Cancel",null).setPositiveButton("Restore",(d,w)->launchRequest(uris,false)).show();
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request!=TRASH&&request!=RESTORE)return;
        if(result==RESULT_OK){
            if(request==TRASH){Set<String> s=new HashSet<>();for(Uri u:pending)s.add(u.toString());getPreferences(0).edit().putStringSet("last",s).apply();}
            else getPreferences(0).edit().remove("last").apply();
            pending.clear();Toast.makeText(this,"Android approved the request. Refreshing library…",Toast.LENGTH_LONG).show();startScan();
        }else{pending.clear();notice("No approval received","No change was confirmed by Android. Rescan if needed.");}
    }
    void notice(String title,String msg){new AlertDialog.Builder(this).setTitle(title).setMessage(msg).setPositiveButton("OK",null).show();}
    void preview(Photo p){
        ImageView iv=new ImageView(this);iv.setAdjustViewBounds(true);iv.setMinimumHeight(dp(220));iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(p.name).setView(iv).setMessage(p.w+" × "+p.h+" • "+human(p.bytes)+"\n"+p.reason()).setPositiveButton("Close",null).create();
        dialog.show();
        thumbnails.execute(()->{
            try{
                Bitmap b=ImageDecoder.decodeBitmap(ImageDecoder.createSource(getContentResolver(),p.uri),(decoder,info,src)->{
                    Size sz=info.getSize();double scale=Math.min(1,1100.0/Math.max(sz.getWidth(),sz.getHeight()));
                    decoder.setTargetSize(Math.max(1,(int)(sz.getWidth()*scale)),Math.max(1,(int)(sz.getHeight()*scale)));
                });
                runOnUiThread(()->{if(dialog.isShowing())iv.setImageBitmap(b);});
            }catch(Exception e){runOnUiThread(()->{if(dialog.isShowing())dialog.setMessage("Preview unavailable: "+p.reason());});}
        });
    }
    void compare(Photo anchor){
        List<List<Photo>> groups=tab.equals("Exact")?exact:similar;
        List<Photo> group=null;
        for(List<Photo> g:groups)if(g.get(0)==anchor){group=g;break;}
        if(group==null)return;
        HorizontalScrollView scroll=new HorizontalScrollView(this);
        LinearLayout cards=new LinearLayout(this);cards.setPadding(dp(8),dp(8),dp(8),dp(8));scroll.addView(cards);
        int max=Math.min(group.size(),20);
        for(int i=0;i<max;i++){
            Photo p=group.get(i);LinearLayout column=vertical();column.setPadding(dp(5),0,dp(5),0);
            cards.addView(column,new LinearLayout.LayoutParams(dp(150),-2));
            column.addView(label(i==0?"Recommended keep":"Alternative "+i,12,i==0?GREEN:MUTED,true));
            ImageView image=new ImageView(this);image.setScaleType(ImageView.ScaleType.FIT_CENTER);image.setBackgroundColor(0xffe0e9e4);
            column.addView(image,new LinearLayout.LayoutParams(-1,dp(180)));
            column.addView(label(p.name,12,INK,true));
            column.addView(label(human(p.bytes)+" · "+(p.m==null?"No score":Math.round(p.m.score)+"/100"),12,MUTED,false));
            CheckBox check=new CheckBox(this);check.setText("Select");check.setChecked(selected.contains(p.uri.toString()));
            check.setOnCheckedChangeListener((v,on)->{if(on)selected.add(p.uri.toString());else selected.remove(p.uri.toString());updateSelection();});
            column.addView(check);image.setOnClickListener(v->preview(p));
            thumbnails.execute(()->{try{
                Bitmap b=getContentResolver().loadThumbnail(p.uri,new Size(400,400),null);
                runOnUiThread(()->{if(!destroyed)image.setImageBitmap(b);});
            }catch(Exception ignored){}});
        }
        AlertDialog d=new AlertDialog.Builder(this).setTitle("Compare "+group.size()+" photos").setView(scroll)
            .setNegativeButton("Close",null).create();
        d.setOnDismissListener(x->{adapter.notifyDataSetChanged();updateSelection();});
        if(group.size()>max)d.setTitle("Compare first "+max+" · all "+group.size()+" in list");
        d.show();
    }
    class ReviewAdapter extends BaseAdapter {
        public int getCount(){return rows.size();}
        public Object getItem(int i){return rows.get(i);}
        public long getItemId(int i){return i;}
        public View getView(int position,View convert,android.view.ViewGroup parent){
            Row row=rows.get(position);Photo p=row.p;String key=p.uri.toString();
            LinearLayout card=vertical();card.setPadding(dp(9),dp(8),dp(9),dp(8));
            GradientDrawable bg=new GradientDrawable();bg.setColor(0xffffffff);bg.setCornerRadius(dp(12));card.setBackground(bg);
            if(!row.group.isEmpty())card.addView(label(row.group+(row.best?"  ·  Recommended keep":""),12,row.best?GREEN:MUTED,true));
            LinearLayout line=new LinearLayout(MainActivity.this);line.setGravity(Gravity.CENTER_VERTICAL);card.addView(line);
            ImageView img=new ImageView(MainActivity.this);img.setScaleType(ImageView.ScaleType.CENTER_CROP);img.setBackgroundColor(0xffe0e9e4);
            line.addView(img,new LinearLayout.LayoutParams(dp(104),dp(104)));img.setContentDescription("Preview "+p.name);img.setOnClickListener(v->preview(p));
            Bitmap cached=cache.get(key);
            if(cached!=null)img.setImageBitmap(cached);
            else thumbnails.execute(()->{
                try{
                    Bitmap b=getContentResolver().loadThumbnail(p.uri,new Size(240,240),null);cache.put(key,b);
                    runOnUiThread(()->{if(!destroyed)img.setImageBitmap(b);});
                }catch(Exception ignored){}
            });
            LinearLayout info=vertical();info.setPadding(dp(10),0,dp(2),0);line.addView(info,new LinearLayout.LayoutParams(0,-2,1));
            TextView name=label(p.name,14,INK,true);name.setMaxLines(2);name.setEllipsize(android.text.TextUtils.TruncateAt.END);info.addView(name);
            info.addView(label(human(p.bytes)+" · "+p.w+"×"+p.h,12,MUTED,false));
            info.addView(label(p.m==null?"Score unavailable":"Quality "+Math.round(p.m.score)+"/100",13,GREEN,true));
            info.addView(label(p.reason(),12,MUTED,false));
            CheckBox check=new CheckBox(MainActivity.this);check.setChecked(selected.contains(key));check.setContentDescription("Select "+p.name+" for trash");
            check.setEnabled(!scanning);
            check.setOnCheckedChangeListener((v,on)->{if(on)selected.add(key);else selected.remove(key);updateSelection();});
            line.addView(check,new LinearLayout.LayoutParams(dp(44),dp(48)));
            if(row.best)card.addView(button("Compare group",()->compare(p)));
            return card;
        }
    }
}
