package io.github.yyan115.opentune.companion;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Stands in for the picker of the system: it answers with a folder or with files of
 * {@link OutsideProvider} and grants the access to them as the picker does. It makes the files
 * that it answers with.
 */
public class PickerActivity extends Activity {
    /** The name of the folder to pick. Without it, files are picked. */
    public static final String FOLDER = "folder";

    /** How many songs the picked folder holds, or how many files are picked. */
    public static final String SONGS = "songs";

    private static final int RATE = 8000;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        String authority = getPackageName() + ".outside";
        String folder = getIntent().getStringExtra(FOLDER);
        String name = folder == null ? "single" : folder;
        File directory = new File(OutsideProvider.base(this), name);
        int songs = getIntent().getIntExtra(SONGS, 0);
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IllegalStateException("No folder " + directory);
        }
        ClipData files = null;
        for (int number = 0; number < songs; number++) {
            String file = name + " " + number + ".wav";
            write(new File(directory, file), number);
            Uri uri = DocumentsContract.buildDocumentUri(
                authority, OutsideProvider.ROOT + "/" + name + "/" + file);
            if (files == null) {
                files = ClipData.newRawUri("files", uri);
            } else {
                files.addItem(new ClipData.Item(uri));
            }
        }
        Intent answer = new Intent().addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        if (folder == null) {
            answer.setClipData(files);
        } else {
            answer.setData(DocumentsContract.buildTreeDocumentUri(
                authority, OutsideProvider.ROOT + "/" + folder));
            answer.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        }
        setResult(RESULT_OK, answer);
        finish();
    }

    // A short sound of its own length, so that no two files are the same.
    private static void write(File file, int number) {
        int samples = RATE / 5 + number * 8;
        ByteBuffer wave = ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN);
        wave.put("RIFF".getBytes()).putInt(36 + samples * 2).put("WAVE".getBytes());
        wave.put("fmt ".getBytes()).putInt(16).putShort((short) 1).putShort((short) 1);
        wave.putInt(RATE).putInt(RATE * 2).putShort((short) 2).putShort((short) 16);
        wave.put("data".getBytes()).putInt(samples * 2);
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(wave.array());
        } catch (IOException error) {
            throw new IllegalStateException(error);
        }
    }
}
