import com.vendorfruit.fruit.api.FruitChecksApi;
import com.vendorfruit.fruit.runtime.Ref;
import com.vendorfruit.fruit.types.Pizza;
import com.vendorfruit.fruit.types.SALogger;
import com.vendorfruit.fruit.types.SysTrAdd;
import com.vendorfruit.fruit.types.SysTrAddMh;
import com.vendorfruit.fruit.types.SysTrack;
import com.vendorfruit.fruit.types.UDPChannel;
import com.vendorfruit.fruit.types.UDPChannelSingle;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

// The user's fruit_store_types.hpp through the generated API, into C++ and back: each line is "<what>: <result>",
// checked by runtime.sh against what the C++ functions compute.
public class Fruit {
    static String n(double d) {
        return String.format("%.1f", d);
    }

    static List<Double> zeros(int size, int index, double value) {
        List<Double> list = new ArrayList<>(Collections.nCopies(size, 0.0));
        list.set(index, value);
        return list;
    }

    public static void main(String[] args) {
        // Pizza: 64 KB, data and Dataa
        List<Double> dataa = zeros(8000, 7999, 99.0);
        dataa.set(0, 0.25);
        Pizza pizza = Pizza.builder().time(1.5).portSrc(2).portDes(3).data(zeros(5, 4, 7.0)).nEffectifveLen(9)
                .dataa(dataa).build();
        System.out.println("pizza in: " + n(FruitChecksApi.pizzaSum(pizza)) + " " + Pizza.LAYOUT.byteSize());
        Ref<Pizza> filled = new Ref<>();
        FruitChecksApi.pizzaFill(filled, 2);
        Pizza p = filled.get();
        System.out.println("pizza out: " + p.getTime() + " " + p.getPortDes() + " " + p.getData().get(4) + " "
                + p.getNEffectifveLen() + " " + p.getDataa().get(7999));

        // SysTrack: 252 fields, the renamed ones (ba11, baa11, kllla11, klllaa11) among them
        SysTrack track = SysTrack.builder().a1(1).f10(List.of(0, 0, 3)).ba11(14).baa11(15).kllla11(16).klllaa11(17.5)
                .lllaa11(18).alllb21(19).llljjae191(20.5).jjaf301(zeros(60, 59, 21.5)).build();
        System.out.println("sys track in: " + n(FruitChecksApi.sysTrackSum(track)) + " " + SysTrack.LAYOUT.byteSize());
        Ref<SysTrack> out = new Ref<>();
        FruitChecksApi.sysTrackFill(out);
        SysTrack t = out.get();
        SysTrack expected = SysTrack.builder().a1(1).ba11(2).baa11(3).kllla11(4).klllaa11(5.5).lllaa11(6).alllb21(7)
                .jjaf301(zeros(60, 59, 8.5)).build();
        System.out.println("sys track out: " + t.getA1() + " " + t.getBa11() + " " + t.getBaa11() + " " + t.getKllla11()
                + " " + t.getKlllaa11() + " " + t.getLllaa11() + " " + t.getAlllb21() + " " + t.getJjaf301().get(59)
                + " " + t.equals(expected));

        // SysTrAdd: an array of 15 structs
        List<SysTrAddMh> mh = new ArrayList<>();
        for (int i = 0; i < 15; i++) {
            SysTrAddMh.Builder b = SysTrAddMh.builder().k(i).x(List.of(0.0, 0.0, i + 0.5));
            if (i == 14) b.a(List.of(0.0, 0.0, 0.0, 1403.0));
            mh.add(b.build());
        }
        System.out.println("sys tr add in: " + n(FruitChecksApi.sysTrAddSum(SysTrAdd.builder().mh(mh).build())) + " "
                + SysTrAdd.LAYOUT.byteSize());

        // SALogger: three pointers into memory Java allocated
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment count = arena.allocateFrom(ValueLayout.JAVA_DOUBLE, 2);
            MemorySegment flag = arena.allocateFrom(ValueLayout.JAVA_DOUBLE, 1);
            MemorySegment buffer = arena.allocate(ValueLayout.JAVA_DOUBLE, 64);
            for (int i = 0; i < 64; i++) buffer.setAtIndex(ValueLayout.JAVA_DOUBLE, i, i);
            SALogger logger = SALogger.builder().sizeOfLoggerBuffer(64).nEffectiveLoggerBuffer(count)
                    .needToFlushFlag(flag).pLoggerData(buffer).build();
            System.out.println("logger in: " + n(FruitChecksApi.loggerSum(logger)) + " " + SALogger.LAYOUT.byteSize());
        }

        // UDPChannel: 32 KB
        List<UDPChannelSingle> channels = new ArrayList<>(Collections.nCopies(15, UDPChannelSingle.empty()));
        channels.set(14, UDPChannelSingle.builder().data(zeros(250, 249, 14249.0)).length(14).build());
        UDPChannel udp = UDPChannel.builder()
                .main(UDPChannelSingle.builder().data(zeros(250, 249, 249.0)).length(250).build()).mh(channels).build();
        System.out.println("udp in: " + n(FruitChecksApi.udpSum(udp)) + " " + UDPChannel.LAYOUT.byteSize());
    }
}
