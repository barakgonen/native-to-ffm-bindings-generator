import com.vendorwire.wire.api.WireApi;
import com.vendorwire.wire.types.Block;
import com.vendorwire.wire.types.Config;
import com.vendorwire.wire.types.Frame;
import com.vendorwire.wire.runtime.NativeCallback;
import com.vendorwire.wire.runtime.Ref;
import com.vendorwire.wire.runtime.SafeWrapper;
import com.vendorwire.wire.types.Header;
import com.vendorwire.wire.types.Anchor;
import com.vendorwire.wire.types.Job;
import com.vendorwire.wire.types.Track;
import com.vendorwire.wire.types.Visitor;
import com.vendorwire.wire.types.Session;
import com.vendorwire.wire.types.Setting;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

// The wire provider's structs and enum through the generated API: each line is "<what>: <result>", checked by
// runtime.sh.
public class Wire {
    public static void main(String[] args) {
        // packed: the int is at offset 1, in C++ and in Java
        System.out.println("packed in: " + WireApi.headerLength(Header.builder().tag((byte) 'h').length(1234).build()));
        Header made = WireApi.makeHeader((byte) 'x', 77);
        System.out.println("packed out: " + (char) made.getTag() + " " + made.getLength());

        // alignas(16): every Block the API passes is 16-aligned, wherever the scratch memory's top is
        int misaligned = 0;
        for (int i = 0; i < 64; i++) {
            Block b = Block.builder().values(List.of(1f, 2f, (float) i)).build();
            WireApi.headerLength(Header.builder().tag((byte) 'h').length(i).build());   // moves the scratch top by 5
            misaligned += WireApi.blockMisalignment(b);
            if (WireApi.blockSum(b) != 3f + i) throw new AssertionError("blockSum " + i);
        }
        System.out.println("aligned: " + misaligned + " misaligned of 64, Block alignment "
                + Block.LAYOUT.byteAlignment());

        // an enum value the Java enum has no constant for: kept, and written back as it was
        Setting s = WireApi.newerSetting();
        System.out.println("unknown enum: " + s.getMode() + " " + s.getModeValue() + " " + s);
        System.out.println("round trip: " + WireApi.modeOf(s) + " " + WireApi.modeOf(s.toBuilder().id(2).build())
                + " " + WireApi.modeOf(Setting.builder().modeValue(9).build()));

        // a field that depends on a define the pom gives (providerDefines): both the C view and C++ see it
        System.out.println("define: " + WireApi.configExtra(Config.builder().version(1).extra(1L << 40).flags(5).build())
                + " " + WireApi.configFlags(Config.builder().flags(5).build()));

        // an opaque class: typed handles, in and out, in a struct field, and equal when they point to the same object
        Session s7 = WireApi.openSession(7);
        Ref<Session> into = new Ref<>();
        int rc = WireApi.openSessionInto(8, into);
        Ref<Session> untouched = new Ref<>(s7);
        int rcBad = WireApi.openSessionInto(-1, untouched);
        Job job = WireApi.makeJob(1, s7);
        System.out.println("handles: " + WireApi.sessionId(s7) + " " + rc + " " + WireApi.sessionId(into.get()) + " "
                + rcBad + " " + (untouched.get() == s7 || untouched.get().equals(s7)) + " " + job.getSession().equals(s7)
                + " " + WireApi.jobSessionId(job) + " " + WireApi.jobSessionId(Job.builder().number(2).build())
                + " " + Session.of(s7.address()).equals(s7) + " " + (Session.of(java.lang.foreign.MemorySegment.NULL) == null));
        try {
            WireApi.sessionId(null);
            System.out.println("null reference: accepted");
        } catch (NullPointerException e) {
            System.out.println("null reference: " + e.getMessage());
        }
        WireApi.closeSession(s7);
        WireApi.closeSession(into.get());
        WireApi.closeSession(null);                                  // delete nullptr: fine

        // optional outputs: Ref.none() passes NULL, and the function skips that output; null is still a mistake
        Ref<Integer> count = new Ref<>();
        Ref<Double> mean = new Ref<>();
        WireApi.stats(count, Ref.none());
        WireApi.stats(Ref.none(), mean);
        WireApi.stats(Ref.none(), Ref.none());
        String nullRef;
        try {
            WireApi.stats(null, mean);
            nullRef = "accepted";
        } catch (NullPointerException e) {
            nullRef = "rejected";
        }
        System.out.println("optional outputs: " + count.get() + " " + mean.get() + " null " + nullRef);

        // errno, as the provider function left it (0 when it did not set it)
        int failed = WireApi.failWithErrno(34);
        int errno = SafeWrapper.lastErrno();
        WireApi.headerLength(Header.builder().tag((byte) 'h').length(1).build());
        System.out.println("errno: " + failed + " " + errno + " " + SafeWrapper.lastErrno());

        // callbacks: Java types in, a result out, during the call; from a provider thread; kept by the provider
        StringBuilder seen = new StringBuilder();
        int sum = WireApi.visitAll(3, (h, mode, label, user) -> {
            seen.append((char) h.getTag()).append(h.getLength()).append(mode).append(label).append(' ');
            return h.getLength() * 10;
        }, java.lang.foreign.MemorySegment.NULL);
        System.out.println("callback: " + sum + " " + seen.toString().strip());
        java.util.concurrent.atomic.AtomicInteger visits = new java.util.concurrent.atomic.AtomicInteger();
        String thrown;
        try {
            WireApi.visitAll(5, (h, mode, label, user) -> {
                if (visits.incrementAndGet() == 2) throw new IllegalStateException("visitor gave up");
                return 1;
            }, java.lang.foreign.MemorySegment.NULL);
            thrown = "nothing";
        } catch (IllegalStateException e) {
            thrown = e.getMessage();
        }
        System.out.println("callback exception: " + thrown + " after " + visits.get() + " calls");
        java.util.Set<String> threads = java.util.concurrent.ConcurrentHashMap.newKeySet();
        java.util.concurrent.atomic.AtomicInteger counted = new java.util.concurrent.atomic.AtomicInteger();
        WireApi.countOnThread(100, i -> {
            counted.addAndGet(i);
            threads.add(Thread.currentThread().getName());
        });
        System.out.println("other thread: " + counted.get() + " " + !threads.contains(Thread.currentThread().getName()));
        java.util.List<Integer> events = new java.util.concurrent.CopyOnWriteArrayList<>();
        java.util.List<String> uncaught = new java.util.concurrent.CopyOnWriteArrayList<>();
        Thread.currentThread().setUncaughtExceptionHandler((t, e) -> uncaught.add(e.getMessage()));
        try (java.lang.foreign.Arena listeners = java.lang.foreign.Arena.ofShared()) {
            NativeCallback<WireApi.RegisterListenerListener> listener = WireApi.RegisterListenerListener.allocate(event -> {
                if (event < 0) throw new IllegalArgumentException("negative event " + event);
                events.add(event);
            }, listeners);
            WireApi.registerListener(listener);
            WireApi.fireEvent(1);
            WireApi.fireEvent(-1);                                   // its exception: the uncaught handler
            WireApi.fireEvent(2);
            WireApi.unregisterListener();
        }
        WireApi.fireEvent(3);                                       // unregistered: not called
        System.out.println("listener: " + events + " uncaught " + uncaught);
        for (int i = 0; i < 20000; i++) WireApi.visitAll(1, (h, mode, label, user) -> 1, java.lang.foreign.MemorySegment.NULL);
        System.out.println("callback calls: done");

        // pointer fields: never followed when read, the same address when written back, caller-chosen memory
        Track garbage = WireApi.garbageTrack();
        System.out.println("garbage pointer: " + garbage.getId() + " 0x" + Long.toHexString(garbage.getAnchor().address().address()));
        Track mine = WireApi.providerTrack();
        System.out.println("identity: " + WireApi.anchoredToProvider(mine) + " "
                + WireApi.anchoredToProvider(mine.toBuilder().id(5).build()) + " " + mine.getAnchor().get().getX()
                + " " + mine.getAnchor().equals(WireApi.providerTrack().getAnchor()));
        mine.getAnchor().set(Anchor.builder().x(9).y(9).build());
        System.out.println("write through: " + WireApi.providerAnchorSum());
        try (java.lang.foreign.Arena anchors = java.lang.foreign.Arena.ofConfined()) {
            Track own = Track.builder().id(3).anchor(Anchor.builder().x(1).y(2).build().toPointer(anchors)).build();
            WireApi.storeTrack(own);
            System.out.println("caller memory: " + WireApi.storedAnchorSum() + " " + (Track.builder().build().getAnchor() == null));
            WireApi.storeTrack(Track.EMPTY);                         // before the arena frees the Anchor
        }

        // 64 KB arguments, more than the scratch memory: on platform and virtual threads, and memory stays flat
        List<Double> samples = new ArrayList<>(Collections.nCopies(8192, 0.5));
        Frame f = Frame.builder().n(8192).samples(samples).build();
        double t = 0;
        for (int i = 0; i < 2000; i++) t = WireApi.total(f);
        long before = rss();
        for (int i = 0; i < 20000; i++) t = WireApi.total(f);
        long grown = rss() - before;
        double[] onVirtual = new double[1];
        Thread v = Thread.ofVirtual().start(() -> onVirtual[0] = WireApi.total(f));
        try {
            v.join();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
        System.out.println("big argument: " + t + " " + onVirtual[0] + (grown < 64 ? " memory flat" : " memory grew " + grown + " MB"));
    }

    static long rss() {
        try {
            for (String l : java.nio.file.Files.readAllLines(java.nio.file.Path.of("/proc/self/status"))) {
                if (l.startsWith("VmRSS:")) return Long.parseLong(l.replaceAll("\\D", "")) / 1024;
            }
        } catch (java.io.IOException e) {
            // no /proc: not measured
        }
        return 0;
    }
}
