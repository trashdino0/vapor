package dev.vapor.file;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * A temporary sibling for one output file.
 *
 * <p>Pipeline passes write to {@link #temp()}; {@link #commit()} replaces the
 * real target only after every pass has succeeded. If the run fails or is
 * cancelled, {@link #close()} deletes the temporary file and an existing output
 * is left untouched. Temporary files live in the target's directory, so the
 * final move is an atomic rename on the same filesystem.</p>
 */
public final class OutputTransaction implements AutoCloseable {

    private final Path target;
    private final Path temp;
    private boolean committed;

    private OutputTransaction(Path target, Path temp) {
        this.target = target;
        this.temp = temp;
    }

    /**
     * Create a temporary file beside {@code target}, creating parent directories
     * as needed. The returned transaction owns the temp file until it is closed.
     */
    public static OutputTransaction create(Path target, String kind) throws IOException {
        Path absolute = target.toAbsolutePath().normalize();
        Path parent = absolute.getParent();
        if (parent == null) {
            throw new IOException("no parent directory for " + target);
        }
        Files.createDirectories(parent);
        String name = absolute.getFileName() == null ? "output" : absolute.getFileName().toString();
        String safe = name.replaceAll("[^A-Za-z0-9._-]", "-");
        if (safe.length() > 32) {
            safe = safe.substring(0, 32);
        }
        String prefix = ".vapor-" + kind + "-" + safe + "-";
        if (prefix.length() < 3) {
            prefix = ".vapor-";
        }
        return new OutputTransaction(absolute, Files.createTempFile(parent, prefix, ".tmp"));
    }

    /** Absolute, normalized final path. */
    public Path target() {
        return target;
    }

    /** Temporary path the pipeline should write to. */
    public Path temp() {
        return temp;
    }

    /** Atomically replace the target with the completed temporary file. */
    public void commit() throws IOException {
        if (committed) {
            return;
        }
        moveReplacing(temp, target);
        committed = true;
    }

    /** Delete an uncommitted temporary file; safe to call more than once. */
    @Override
    public void close() {
        if (committed) {
            return;
        }
        try {
            Files.deleteIfExists(temp);
        } catch (IOException ignored) {
            // Best-effort cleanup; the run's primary result/error is more useful.
        }
    }

    /** Move {@code from} over {@code to}, preferring an atomic rename. */
    public static void moveReplacing(Path from, Path to) throws IOException {
        try {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException | FileAlreadyExistsException
                 | UnsupportedOperationException e) {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
