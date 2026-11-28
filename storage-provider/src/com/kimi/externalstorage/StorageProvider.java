package com.kimi.externalstorage;

import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 最小化的内部存储 DocumentsProvider。
 * ROM 删掉了 com.android.externalstorage, 导致「文件」App 没有内部存储入口。
 * 这里只实现浏览/打开所需的最小集合, 根目录固定为 /storage/emulated/0。
 */
public class StorageProvider extends DocumentsProvider {

    private static final String TAG = "KimiStorage";
    private static final String ROOT_ID = "primary";
    private static final File BASE = new File("/storage/emulated/0");

    private static final String[] DEFAULT_ROOT_PROJECTION = new String[]{
            Root.COLUMN_ROOT_ID,
            Root.COLUMN_DOCUMENT_ID,
            Root.COLUMN_TITLE,
            Root.COLUMN_FLAGS,
            Root.COLUMN_ICON,
            Root.COLUMN_AVAILABLE_BYTES
    };

    private static final String[] DEFAULT_DOC_PROJECTION = new String[]{
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_SIZE,
            Document.COLUMN_FLAGS,
            Document.COLUMN_SUMMARY
    };

    @Override
    public boolean onCreate() {
        android.util.Log.i(TAG, "onCreate");
        return true;
    }

    /* ---------------- roots ---------------- */

    @Override
    public Cursor queryRoots(String[] projection) {
        android.util.Log.i(TAG, "queryRoots");
        android.util.Log.i(TAG, "queryRoots");
        String[] cols = projection != null ? projection : DEFAULT_ROOT_PROJECTION;
        MatrixCursor cursor = new MatrixCursor(cols, 1);
        MatrixCursor.RowBuilder row = cursor.newRow();
        put(row, cols, Root.COLUMN_ROOT_ID, ROOT_ID);
        put(row, cols, Root.COLUMN_DOCUMENT_ID, docId(BASE));
        put(row, cols, Root.COLUMN_TITLE, "内部存储");
        put(row, cols, Root.COLUMN_FLAGS,
                Root.FLAG_LOCAL_ONLY | Root.FLAG_SUPPORTS_IS_CHILD);
        put(row, cols, Root.COLUMN_ICON, android.R.drawable.ic_menu_agenda);
        put(row, cols, Root.COLUMN_AVAILABLE_BYTES, BASE.getFreeSpace());
        return cursor;
    }

    /* ---------------- documents ---------------- */

    @Override
    public Cursor queryDocument(String documentId, String[] projection) throws FileNotFoundException {
        String[] cols = projection != null ? projection : DEFAULT_DOC_PROJECTION;
        MatrixCursor cursor = new MatrixCursor(cols, 1);
        addDocumentRow(cursor, cols, fileForDocId(documentId));
        return cursor;
    }

    @Override
    public Cursor queryChildDocuments(String parentDocumentId, String[] projection, String sortOrder)
            throws FileNotFoundException {
        String[] cols = projection != null ? projection : DEFAULT_DOC_PROJECTION;
        android.util.Log.i(TAG, "queryChildDocuments " + parentDocumentId);
        MatrixCursor cursor = new MatrixCursor(cols, 16);
        File dir = fileForDocId(parentDocumentId);
        File[] files = dir.listFiles();
        if (files != null) {
            List<File> sorted = new ArrayList<File>();
            for (File f : files) sorted.add(f);
            java.util.Collections.sort(sorted, new java.util.Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    boolean da = a.isDirectory();
                    boolean db = b.isDirectory();
                    if (da != db) return da ? -1 : 1;
                    return a.getName().compareToIgnoreCase(b.getName());
                }
            });
            for (File f : sorted) {
                addDocumentRow(cursor, cols, f);
            }
        }
        return cursor;
    }

    @Override
    public String getDocumentType(String documentId) throws FileNotFoundException {
        return mimeType(fileForDocId(documentId));
    }

    @Override
    public boolean isChildDocument(String parentDocumentId, String documentId) {
        try {
            File parent = fileForDocId(parentDocumentId).getCanonicalFile();
            File child = fileForDocId(documentId).getCanonicalFile();
            String p = parent.getPath();
            String c = child.getPath();
            return c.equals(p) || c.startsWith(p.endsWith("/") ? p : p + "/");
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public ParcelFileDescriptor openDocument(String documentId, String mode,
                                             CancellationSignal signal) throws FileNotFoundException {
        File file = fileForDocId(documentId);
        int flags = 0;
        if (mode != null && mode.contains("w")) {
            flags = ParcelFileDescriptor.MODE_READ_WRITE
                    | ParcelFileDescriptor.MODE_CREATE
                    | ParcelFileDescriptor.MODE_TRUNCATE;
        } else {
            flags = ParcelFileDescriptor.MODE_READ_ONLY;
        }
        return ParcelFileDescriptor.open(file, flags);
    }

    @Override
    public Cursor querySearchDocuments(String rootId, String query, String[] projection) {
        String[] cols = projection != null ? projection : DEFAULT_DOC_PROJECTION;
        MatrixCursor cursor = new MatrixCursor(cols, 0);
        return cursor;
    }

    /* ---------------- helpers ---------------- */

    private static void addDocumentRow(MatrixCursor cursor, String[] cols, File file) {
        MatrixCursor.RowBuilder row = cursor.newRow();
        put(row, cols, Document.COLUMN_DOCUMENT_ID, docId(file));
        put(row, cols, Document.COLUMN_DISPLAY_NAME, displayName(file));
        put(row, cols, Document.COLUMN_MIME_TYPE, mimeType(file));
        put(row, cols, Document.COLUMN_LAST_MODIFIED, file.lastModified());
        put(row, cols, Document.COLUMN_SIZE, file.isDirectory() ? 0 : file.length());
        put(row, cols, Document.COLUMN_FLAGS, file.isDirectory() ? Document.FLAG_DIR_PREFERS_GRID : 0);
        put(row, cols, Document.COLUMN_SUMMARY, file.isDirectory() ? null : humanSize(file.length()));
    }

    private static void put(MatrixCursor.RowBuilder row, String[] cols, String name, Object value) {
        for (String c : cols) {
            if (c.equals(name)) {
                row.add(name, value);
                return;
            }
        }
    }

    private static String displayName(File file) {
        String n = file.getName();
        return n == null || n.length() == 0 ? "内部存储" : n;
    }

    private static String docId(File file) {
        try {
            String base = BASE.getCanonicalPath();
            String path = file.getCanonicalPath();
            if (path.equals(base)) return ROOT_ID + ":";
            String rel = path.substring(base.length());
            if (rel.startsWith("/")) rel = rel.substring(1);
            return ROOT_ID + ":" + rel;
        } catch (Throwable t) {
            return ROOT_ID + ":";
        }
    }

    private static File fileForDocId(String docId) throws FileNotFoundException {
        if (docId == null) throw new FileNotFoundException("null docId");
        int colon = docId.indexOf(':');
        String rel = docId;
        if (colon >= 0) {
            String root = docId.substring(0, colon);
            rel = docId.substring(colon + 1);
            if (!ROOT_ID.equals(root)) throw new FileNotFoundException("bad root " + docId);
        }
        File f = rel.length() == 0 ? BASE : new File(BASE, rel);
        try {
            String base = BASE.getCanonicalPath();
            String path = f.getCanonicalPath();
            if (!path.equals(base) && !path.startsWith(base + "/")) {
                throw new FileNotFoundException("outside base");
            }
        } catch (java.io.IOException e) {
            throw new FileNotFoundException(e.toString());
        }
        return f;
    }

    private static String mimeType(File file) {
        if (file.isDirectory()) return Document.MIME_TYPE_DIR;
        String name = file.getName();
        int dot = name.lastIndexOf('.');
        if (dot >= 0) {
            String ext = name.substring(dot + 1).toLowerCase();
            String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
            if (mime != null) return mime;
        }
        return "application/octet-stream";
    }

    private static String humanSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return (bytes / 1024) + " KB";
        if (bytes < 1024L * 1024 * 1024) return (bytes / (1024 * 1024)) + " MB";
        return (bytes / (1024L * 1024 * 1024)) + " GB";
    }
}
