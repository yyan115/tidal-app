package io.github.yyan115.opentune.companion;

import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsProvider;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/**
 * A folder tree of another app, so that the app under test needs the access that Android grants,
 * as for a folder of the phone. It serves the files in the folder outside of its own storage. It
 * runs in a process of the test app, without the classes of the app, so it is written in Java.
 */
public class OutsideProvider extends DocumentsProvider {
    static final String ROOT = "root";

    private static final String[] COLUMNS = {
        Document.COLUMN_DOCUMENT_ID,
        Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE,
        Document.COLUMN_FLAGS,
        Document.COLUMN_SIZE,
        Document.COLUMN_LAST_MODIFIED
    };

    static File base(android.content.Context context) {
        return new File(context.getFilesDir(), "outside");
    }

    private File fileOf(String id) throws FileNotFoundException {
        File base = base(getContext());
        File file = new File(base, id.substring(ROOT.length()));
        try {
            if (!file.getCanonicalPath().startsWith(base.getCanonicalPath())) {
                throw new FileNotFoundException(id);
            }
        } catch (IOException error) {
            throw new FileNotFoundException(id);
        }
        return file;
    }

    private String idOf(File file) {
        int start = base(getContext()).getAbsolutePath().length();
        return ROOT + file.getAbsolutePath().substring(start);
    }

    private static String mimeOf(File file) {
        if (file.isDirectory()) return Document.MIME_TYPE_DIR;
        if (file.getName().endsWith(".wav")) return "audio/x-wav";
        if (file.getName().endsWith(".flac")) return "audio/flac";
        return "application/octet-stream";
    }

    private void add(MatrixCursor rows, File file) {
        int flags = file.isDirectory()
            ? Document.FLAG_DIR_SUPPORTS_CREATE | Document.FLAG_SUPPORTS_DELETE
            : Document.FLAG_SUPPORTS_WRITE | Document.FLAG_SUPPORTS_DELETE
                | Document.FLAG_SUPPORTS_RENAME;
        rows.newRow()
            .add(Document.COLUMN_DOCUMENT_ID, idOf(file))
            .add(Document.COLUMN_DISPLAY_NAME, file.getName())
            .add(Document.COLUMN_MIME_TYPE, mimeOf(file))
            .add(Document.COLUMN_FLAGS, flags)
            .add(Document.COLUMN_SIZE, file.length())
            .add(Document.COLUMN_LAST_MODIFIED, file.lastModified());
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor queryRoots(String[] projection) {
        return new MatrixCursor(new String[] {"root_id"});
    }

    @Override
    public Cursor queryDocument(String id, String[] projection) throws FileNotFoundException {
        File file = fileOf(id);
        if (!file.exists()) throw new FileNotFoundException(id);
        MatrixCursor rows = new MatrixCursor(projection == null ? COLUMNS : projection);
        add(rows, file);
        return rows;
    }

    @Override
    public Cursor queryChildDocuments(String parent, String[] projection, String order)
            throws FileNotFoundException {
        File[] files = fileOf(parent).listFiles();
        if (files == null) throw new FileNotFoundException(parent);
        MatrixCursor rows = new MatrixCursor(projection == null ? COLUMNS : projection);
        for (File file : files) add(rows, file);
        return rows;
    }

    @Override
    public ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal signal)
            throws FileNotFoundException {
        return ParcelFileDescriptor.open(fileOf(id), ParcelFileDescriptor.parseMode(mode));
    }

    @Override
    public String createDocument(String parent, String mime, String name)
            throws FileNotFoundException {
        File file = new File(fileOf(parent), name);
        try {
            boolean made = Document.MIME_TYPE_DIR.equals(mime) ? file.mkdir() : file.createNewFile();
            if (!made) throw new FileNotFoundException(name);
        } catch (IOException error) {
            throw new FileNotFoundException(name);
        }
        return idOf(file);
    }

    @Override
    public String renameDocument(String id, String name) throws FileNotFoundException {
        File before = fileOf(id);
        File after = new File(before.getParentFile(), name);
        if (!before.renameTo(after)) throw new FileNotFoundException(id);
        return idOf(after);
    }

    @Override
    public void deleteDocument(String id) throws FileNotFoundException {
        if (!fileOf(id).delete()) throw new FileNotFoundException(id);
    }

    @Override
    public boolean isChildDocument(String parent, String id) {
        return id.startsWith(parent + "/");
    }
}
