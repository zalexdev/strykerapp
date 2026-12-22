package com.stryker.terminal.setup;

import android.app.ProgressDialog;
import android.system.Os;
import android.util.Pair;
import androidx.appcompat.app.AppCompatActivity;

import com.stryker.terminal.utils.NLog;
import com.stryker.terminal.backend.EmulatorDebug;
import com.stryker.terminal.component.config.NeoTermPath;
import com.stryker.terminal.utils.NLog;

import java.io.*;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

final class SetupThread extends Thread {
  // Bounds against zip bombs in a user-picked backup / downloaded bootstrap.
  private static final long MAX_EXTRACTED_BYTES = 4L * 1024 * 1024 * 1024;
  private static final int MAX_ENTRIES = 200_000;
  private static final int MAX_SYMLINKS = 10_000;

  private final SourceConnection sourceConnection;
  private final File prefixPath;
  private final AppCompatActivity activity;
  private final ResultListener resultListener;
  private final ProgressDialog progressDialog;

  public SetupThread(AppCompatActivity activity, SourceConnection sourceConnection,
                     File prefixPath, ResultListener resultListener,
                     ProgressDialog progressDialog) {
    this.activity = activity;
    this.sourceConnection = sourceConnection;
    this.prefixPath = prefixPath;
    this.resultListener = resultListener;
    this.progressDialog = progressDialog;
  }

  @Override
  public void run() {
    try {
      final String stagingPrefixPath = NeoTermPath.ROOT_PATH + "/usr-staging";
      final File stagingPrefixFile = new File(stagingPrefixPath);

      if (stagingPrefixFile.exists()) {
        deleteFolder(stagingPrefixFile);
      }

      if (!stagingPrefixFile.mkdirs() && !stagingPrefixFile.isDirectory()) {
        throw new RuntimeException("Failed to create staging directory");
      }
      final String stagingRoot = stagingPrefixFile.getCanonicalPath();

      long totalReadBytes = 0;
      long extractedBytes = 0;
      int entryCount = 0;
      final byte[] buffer = new byte[8096];
      final List<Pair<String, String>> symlinks = new ArrayList<>(50);


      try (ZipInputStream zipInput = new ZipInputStream(sourceConnection.getInputStream())) {
        ZipEntry zipEntry;

        int totalBytes = sourceConnection.getSize();

        while ((zipEntry = zipInput.getNextEntry()) != null) {
          if (++entryCount > MAX_ENTRIES) {
            throw new RuntimeException("Bootstrap archive has too many entries");
          }
          if (zipEntry.getCompressedSize() > 0) {
            totalReadBytes += zipEntry.getCompressedSize();
          }

          final long totalReadBytesFinal = totalReadBytes;
          final int totalBytesFinal = totalBytes;

          activity.runOnUiThread(() -> {
            try {
              double progressFloat = ((double) totalReadBytesFinal) / ((double) totalBytesFinal) * 100.0;
              progressDialog.setProgress((int) progressFloat);
            } catch (RuntimeException ignore) {
            }
          });

          if (zipEntry.getName().contains("SYMLINKS.txt")) {
            BufferedReader symlinksReader = new BufferedReader(new InputStreamReader(zipInput));
            String line;
            while ((line = symlinksReader.readLine()) != null) {
              if (line.isEmpty()) {
                continue;
              }
              String[] parts = line.split("←");
              if (parts.length != 2)
                throw new RuntimeException("Malformed symlink line: " + line);
              if (symlinks.size() >= MAX_SYMLINKS)
                throw new RuntimeException("Bootstrap archive has too many symlinks");
              String oldPath = parts[0];
              // The link itself must land inside the staging prefix, and a
              // relative target must resolve inside it too. Absolute targets
              // (e.g. /data/data/.../files/bootroot) are rejected outright:
              // a link escaping the prefix would let a later write through
              // it overwrite files the app runs as root.
              File linkFile = containedFile(stagingRoot, parts[1]);
              if (linkFile.getCanonicalPath().equals(stagingRoot))
                throw new RuntimeException("Refusing symlink over prefix root: " + line);
              if (oldPath.isEmpty() || new File(oldPath).isAbsolute())
                throw new RuntimeException("Refusing absolute symlink target: " + line);
              File resolvedTarget = new File(linkFile.getParentFile(), oldPath);
              if (!isContained(stagingRoot, resolvedTarget.getCanonicalPath()))
                throw new RuntimeException("Refusing symlink escaping prefix: " + line);
              symlinks.add(Pair.create(oldPath, linkFile.getAbsolutePath()));
            }
          } else {
            String zipEntryName = zipEntry.getName();
            // Zip-slip guard: ../bootroot (or an absolute path) must never
            // write outside the staging prefix.
            File targetFile = containedFile(stagingRoot, zipEntryName);
            if (zipEntry.isDirectory()) {
              if (!targetFile.isDirectory() && !targetFile.mkdirs())
                throw new RuntimeException("Failed to create directory: " + targetFile.getAbsolutePath());
            } else {
              File parent = targetFile.getParentFile();
              if (parent != null && !parent.isDirectory() && !parent.mkdirs())
                throw new RuntimeException("Failed to create directory: " + parent.getAbsolutePath());
              try (FileOutputStream outStream = new FileOutputStream(targetFile)) {
                int readBytes;
                while ((readBytes = zipInput.read(buffer)) != -1) {
                  extractedBytes += readBytes;
                  if (extractedBytes > MAX_EXTRACTED_BYTES)
                    throw new RuntimeException("Bootstrap archive expands past the size limit");
                  outStream.write(buffer, 0, readBytes);
                }
              }
              if (zipEntryName.startsWith("bin/") || zipEntryName.startsWith("libexec") || zipEntryName.startsWith("lib/apt/methods")) {
                Os.chmod(targetFile.getAbsolutePath(), 0700);
              }
            }
          }
        }
      }

      sourceConnection.close();

      if (symlinks.isEmpty())
        throw new RuntimeException("No SYMLINKS.txt encountered");
      for (Pair<String, String> symlink : symlinks) {
        NLog.INSTANCE.e("Setup", "Linking " + symlink.first + " to " + symlink.second);
        File parent = new File(symlink.second).getParentFile();
        if (parent != null && !parent.isDirectory()) parent.mkdirs();
        Os.symlink(symlink.first, symlink.second);
      }

      if (!stagingPrefixFile.renameTo(prefixPath)) {
        throw new RuntimeException("Unable to rename staging folder");
      }

      activity.runOnUiThread(() -> resultListener.onResult(null));
    } catch (final Exception e) {
      NLog.INSTANCE.e(EmulatorDebug.LOG_TAG, "Bootstrap error", e);
      activity.runOnUiThread(() -> {
        try {
          resultListener.onResult(e);
        } catch (RuntimeException e1) {
        }
      });
    } finally {
      activity.runOnUiThread(() -> {
        try {
          progressDialog.dismiss();
        } catch (RuntimeException e) {
        }
      });
    }
  }

  private static boolean isContained(String root, String canonicalPath) {
    return canonicalPath.equals(root)
      || canonicalPath.startsWith(root + File.separator);
  }

  /** Resolves name under root, refusing absolute paths and .. escapes. */
  private static File containedFile(String root, String name) throws IOException {
    if (name == null || name.isEmpty() || new File(name).isAbsolute()) {
      throw new RuntimeException("Refusing archive entry outside prefix: " + name);
    }
    File target = new File(root, name);
    if (!isContained(root, target.getCanonicalPath())) {
      throw new RuntimeException("Refusing archive entry outside prefix: " + name);
    }
    return target;
  }

  private static void deleteFolder(File fileOrDirectory) throws IOException {
    if (fileOrDirectory.getCanonicalPath().equals(fileOrDirectory.getAbsolutePath()) && fileOrDirectory.isDirectory()) {
      File[] children = fileOrDirectory.listFiles();

      if (children != null) {
        for (File child : children) {
          deleteFolder(child);
        }
      }
    }

    if (!fileOrDirectory.delete()) {
      throw new RuntimeException("Unable to delete "
        + (fileOrDirectory.isDirectory() ? "directory " : "file ")
        + fileOrDirectory.getAbsolutePath());
    }
  }
}
