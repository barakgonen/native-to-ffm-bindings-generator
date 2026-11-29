import io.nativeffm.samples.telemetry.api.TelemetryApi;
import io.nativeffm.samples.telemetry.runtime.NativeLibraries;
import io.nativeffm.samples.telemetry.runtime.SafeException;
import io.nativeffm.samples.telemetry.types.Reading;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * An application of the telemetry bindings, as a user writes it: plain Java. No library names, no loading, no
 * paths, no memory: the first call loads the provider's three libraries from the jar, in their order, by itself.
 * <p>
 * {@code java Main}: calls the API. {@code java Main fail}: the same, where the libraries cannot be loaded.
 * {@code java -Dio.nativeffm.samples.telemetry.autoLoadNativeLibraries=false Main manual <folder>}: an application
 * that loads them itself, from a folder of its own.
 */
public class Main {

    public static void main(String[] args) throws Exception {
        System.out.println("max samples: " + TelemetryApi.TELEMETRY_MAX_SAMPLES);      // a constant: nothing loaded

        Reading reading = Reading.builder().sensorId(7).count(4).samples(List.of(1.0, 2.0, 3.0, 6.0)).build();
        if (args.length > 1 && args[0].equals("manual")) {
            System.out.println("automatic: " + NativeLibraries.isAutoLoad() + ", loaded: " + NativeLibraries.isLoaded());
            try {
                TelemetryApi.mean(reading);
            } catch (IllegalStateException e) {
                System.out.println("before loading: " + e.getMessage());
            }
            NativeLibraries.load(Path.of(args[1]));
            System.out.println("mean: " + TelemetryApi.mean(reading) + ", from " + NativeLibraries.source());
            NativeLibraries.load(Path.of(args[1]));                                   // the same folder: nothing
            try {
                NativeLibraries.load(Path.of("/tmp"));
            } catch (IllegalStateException e) {
                System.out.println("another folder: " + e.getMessage());
            }
            return;
        }
        if (args.length > 0 && args[0].equals("bad-switch")) {
            try {
                TelemetryApi.mean(reading);
            } catch (IllegalArgumentException e) {
                System.out.println("bad switch: " + e.getMessage());
            }
            return;
        }
        if (args.length > 0 && args[0].equals("fail")) {
            for (int attempt = 1; attempt <= 2; attempt++) {
                try {
                    TelemetryApi.mean(reading);
                    System.out.println("attempt " + attempt + ": loaded");
                } catch (UnsatisfiedLinkError e) {
                    System.out.println("attempt " + attempt + ": " + e.getClass().getSimpleName() + ": " + e.getMessage());
                }
            }
            System.out.println("still usable: " + reading.getSamples().size() + " samples");
            return;
        }
        // the first calls, from 8 threads at once: the libraries load once, and every call gets its answer
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            List<Future<Double>> results = new ArrayList<>();
            for (int i = 0; i < 8; i++) results.add(pool.submit(() -> TelemetryApi.mean(reading)));
            List<Double> means = new ArrayList<>();
            for (Future<Double> r : results) means.add(r.get());
            System.out.println("8 threads: " + means.stream().distinct().toList());
        }
        // 10,000 virtual threads, a call each: they borrow scratch memory from a small pool, not a buffer each
        try (ExecutorService virtual = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Double>> results = new ArrayList<>();
            for (int i = 0; i < 10_000; i++) results.add(virtual.submit(() -> TelemetryApi.mean(reading)));
            List<Double> means = new ArrayList<>();
            for (Future<Double> r : results) means.add(r.get());
            System.out.println("10000 virtual threads: " + means.stream().distinct().toList());
        }
        System.out.println("mean: " + TelemetryApi.mean(reading));                     // libtelemetry -> _math
        System.out.println("calibrated: " + TelemetryApi.calibrated(1.5));             // -> _math -> _base
        try {
            TelemetryApi.mean(reading.toBuilder().count(99).build());                  // _base throws
        } catch (SafeException e) {
            System.out.println("error: " + e.getMessage());
        }
    }
}
