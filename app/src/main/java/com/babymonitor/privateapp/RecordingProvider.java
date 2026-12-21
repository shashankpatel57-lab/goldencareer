package com.babymonitor.privateapp;
import android.content.*;
import android.database.*;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.*;

public final class RecordingProvider extends ContentProvider {
    static Uri uri(File file){return new Uri.Builder().scheme("content").authority("com.babymonitor.privateapp.recordings").appendPath(file.getName()).build();}
    @Override public boolean onCreate(){return true;}
    private File resolve(Uri uri)throws FileNotFoundException{
        if(uri.getPathSegments().size()!=1)throw new FileNotFoundException();
        String name=uri.getLastPathSegment();if(name==null||!name.matches("[a-zA-Z0-9_.-]+\\.(m4a|mp4)"))throw new FileNotFoundException();
        File dir=NurseryRecorder.directory(getContext()),f=new File(dir,name);
        try{if(!f.getCanonicalFile().getParentFile().equals(dir.getCanonicalFile())||!f.isFile())throw new FileNotFoundException();}catch(IOException e){throw new FileNotFoundException();}
        return f;
    }
    @Override public String getType(Uri uri){return uri.getLastPathSegment()!=null&&uri.getLastPathSegment().endsWith(".m4a")?"audio/mp4":"video/mp4";}
    @Override public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException{if(!"r".equals(mode))throw new FileNotFoundException();return ParcelFileDescriptor.open(resolve(uri),ParcelFileDescriptor.MODE_READ_ONLY);}
    @Override public Cursor query(Uri uri,String[] projection,String selection,String[] args,String sort){
        String[] cols=projection==null?new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE}:projection;
        MatrixCursor cursor=new MatrixCursor(cols);
        try{File f=resolve(uri);Object[] row=new Object[cols.length];for(int i=0;i<cols.length;i++){if(OpenableColumns.DISPLAY_NAME.equals(cols[i]))row[i]=f.getName();if(OpenableColumns.SIZE.equals(cols[i]))row[i]=f.length();}cursor.addRow(row);}catch(FileNotFoundException ignored){}return cursor;
    }
    @Override public Uri insert(Uri u,ContentValues v){throw new UnsupportedOperationException();}
    @Override public int update(Uri u,ContentValues v,String s,String[] a){throw new UnsupportedOperationException();}
    @Override public int delete(Uri u,String s,String[] a){throw new UnsupportedOperationException();}
}
