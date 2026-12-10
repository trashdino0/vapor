package dev.vapor;

import dev.vapor.config.VaporConfig;
import dev.vapor.context.Context;
import dev.vapor.file.OutputTransaction;
import dev.vapor.pipeline.Pipeline;
import dev.vapor.pipeline.PipelineListener;
import dev.vapor.pipeline.postprocess.JarWrite;
import dev.vapor.pipeline.postprocess.MappingExport;
import dev.vapor.pipeline.postprocess.ResourceFixups;
import dev.vapor.pipeline.preprocess.JarLoad;
import dev.vapor.transform.impl.BlockSplit;
import dev.vapor.transform.impl.DeadCode;
import dev.vapor.transform.impl.FlowFlatten;
import dev.vapor.transform.impl.FlowShuffle;
import dev.vapor.transform.impl.IntObfuscation;
import dev.vapor.transform.impl.MetadataHygiene;
import dev.vapor.transform.impl.Renamer;
import dev.vapor.transform.impl.StringEncryptor;
import dev.vapor.transform.impl.Virtualize;
import dev.vapor.transform.impl.Watermark;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * Shared obfuscation entry point used by both the CLI and the desktop UI.
 *
 * <p>The CLI is deliberately thin: it parses options, loads a config and calls
 * this class. The GUI builds the same {@link Request} from its form, so both
 * front-ends run exactly the same pipeline and produce identical bytes for the
 * same config and input.</p>
 */
public final class Obfuscator {

    private Obfuscator() {
    }

    /**
     * @param cancelled polled between stages and while iterating classes; a
     *                  cancelled run throws {@link java.util.concurrent.CancellationException}
     * @param listener  optional stage progress listener
     */
    public record Request(
            Path input,
            Path output,
            VaporConfig config,
            Path mapping,
            List<Path> libraries,
            BooleanSupplier cancelled,
            PipelineListener listener) {
    }

    public record Result(
            int classCount,
            int resourceCount,
            long inputSize,
            long outputSize,
            double millis) {
    }

    public static Result run(Request request) throws Exception {
        Objects.requireNonNull(request, "request");
        Path input = Objects.requireNonNull(request.input(), "input");
        Path output = Objects.requireNonNull(request.output(), "output");
        VaporConfig config = request.config() == null ? VaporConfig.defaults() : request.config();
        Path mapping = request.mapping();
        List<Path> libraries = request.libraries() == null ? List.of() : List.copyOf(request.libraries());
        BooleanSupplier cancelled = request.cancelled() == null ? () -> false : request.cancelled();
        PipelineListener listener = request.listener() == null ? PipelineListener.NONE : request.listener();

        if (!Files.isRegularFile(input)) {
            throw new IllegalArgumentException("input jar not found: " + input);
        }
        Path absoluteInput = input.toAbsolutePath().normalize();
        Path absoluteOutput = output.toAbsolutePath().normalize();
        Path absoluteMapping = mapping == null ? null : mapping.toAbsolutePath().normalize();
        List<Path> absoluteLibraries = libraries.stream()
                .map(path -> path.toAbsolutePath().normalize())
                .toList();

        if (Files.isDirectory(absoluteOutput)) {
            throw new IllegalArgumentException("output is a directory: " + output);
        }
        if (absoluteMapping != null && Files.isDirectory(absoluteMapping)) {
            throw new IllegalArgumentException("mapping path is a directory: " + mapping);
        }
        requireDifferent("input", absoluteInput, "output", absoluteOutput);
        if (absoluteMapping != null) {
            requireDifferent("mapping", absoluteMapping, "input", absoluteInput);
            requireDifferent("mapping", absoluteMapping, "output", absoluteOutput);
        }
        for (Path library : absoluteLibraries) {
            if (!Files.exists(library)) {
                throw new IllegalArgumentException("library not found: " + library);
            }
            requireDifferent("output", absoluteOutput, "library", library);
            if (absoluteMapping != null) {
                requireDifferent("mapping", absoluteMapping, "library", library);
            }
        }

        long start = System.nanoTime();
        Virtualize virtualize = new Virtualize(config);
        // Every pass writes to a sibling temp file. The real targets are only
        // replaced after the entire pipeline succeeds, so a failure/cancel never
        // truncates an existing jar or leaves a half-written mapping behind.
        try (OutputTransaction outputTx = OutputTransaction.create(absoluteOutput, "out");
             OutputTransaction mappingTx = absoluteMapping == null
                     ? null
                     : OutputTransaction.create(absoluteMapping, "map")) {
            try (Context context = new Context(absoluteInput, absoluteOutput, absoluteLibraries, cancelled)) {
                new Pipeline()
                        .preprocess(new JarLoad(absoluteInput))
                        .transformer(new Watermark(config))
                        .transformer(new Renamer(config))
                        .transformer(new MetadataHygiene(config))
                        .transformer(new StringEncryptor(config))
                        .transformer(virtualize)
                        .transformer(new DeadCode(config))
                        .transformer(new FlowShuffle(config))
                        .transformer(new BlockSplit(config))
                        .transformer(new FlowFlatten(config))
                        .transformer(new Virtualize.Commit(virtualize))
                        .transformer(new IntObfuscation(config))
                        .postprocess(new ResourceFixups())
                        .postprocess(new MappingExport(mappingTx == null ? null : mappingTx.temp()))
                        .postprocess(new JarWrite(outputTx.temp(), config))
                        .run(context, listener);

                int classCount = context.classes().size();
                int resourceCount = context.entries().size() - classCount;
                outputTx.commit();
                if (mappingTx != null) {
                    mappingTx.commit();
                }
                double millis = (System.nanoTime() - start) / 1_000_000.0;
                return new Result(classCount, resourceCount, Files.size(absoluteInput),
                        Files.size(absoluteOutput), millis);
            }
        }
    }

    /** Reject aliases, including existing files reached through a symlink or hard link. */
    private static void requireDifferent(String firstName, Path first,
                                         String secondName, Path second) {
        if (first.equals(second) || sameFile(first, second)) {
            throw new IllegalArgumentException(
                    firstName + " and " + secondName + " must be different files: " + first);
        }
    }

    private static boolean sameFile(Path first, Path second) {
        try {
            return Files.exists(first) && Files.exists(second) && Files.isSameFile(first, second);
        } catch (Exception e) {
            return false;
        }
    }
}
