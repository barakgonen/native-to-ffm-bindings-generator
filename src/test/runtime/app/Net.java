import com.vendornet.netmsg.api.BuiltinTypesApi;
import com.vendornet.netmsg.api.MessagesApi;
import com.vendornet.netmsg.api.UdpApi;
import com.vendornet.netmsg.runtime.Ref;
import com.vendornet.netmsg.types.NetBoth;
import com.vendornet.netmsg.types.NetCounter;
import com.vendornet.netmsg.types.NetField;
import com.vendornet.netmsg.types.NetFrame;
import com.vendornet.netmsg.types.NetHeader;
import com.vendornet.netmsg.types.NetLoose;
import com.vendornet.netmsg.types.NetPacket;
import com.vendornet.netmsg.types.NetSample;
import com.vendornet.netmsg.types.NetTrailer;
import com.vendornet.netmsg.types.UDPChannel;
import com.vendornet.netmsg.types.UDPChannelSingle;
import com.vendornet.netmsg.types.WideText;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

// The network provider's structs through the generated API: each line is "<what>: <result>", checked by runtime.sh.
public class Net {
    public static void main(String[] args) {
        // the 32 KB UDPChannel: built in Java, summed in C++
        List<Double> mainData = new ArrayList<>(Collections.nCopies(250, 0.0));
        mainData.set(0, 1.5);
        mainData.set(249, 2.5);
        List<UDPChannelSingle> mh = new ArrayList<>();
        double expected = 250 + 1.5 + 2.5;
        for (int i = 0; i < 15; i++) {
            List<Double> data = new ArrayList<>(Collections.nCopies(250, 0.0));
            data.set(i, i * 10.0);
            data.set(249, i + 0.5);
            mh.add(UDPChannelSingle.builder().data(data).length(i).build());
            expected += i * (i + 1) + i * 10.0 + i + 0.5;
        }
        UDPChannel channel = UDPChannel.builder()
                .main(UDPChannelSingle.builder().data(mainData).length(250).build()).mh(mh).build();
        System.out.println("udp in: " + (UdpApi.udpChecksum(channel) == expected) + " " + UDPChannel.LAYOUT.byteSize());

        // filled in C++, read back in Java
        Ref<UDPChannel> filled = new Ref<>();
        UdpApi.udpFill(filled, 7);
        UDPChannel f = filled.get();
        System.out.println("udp out: " + f.getMain().getLength() + " " + f.getMain().getData().get(249) + " "
                + f.getMh().get(14).getLength() + " " + f.getMh().get(14).getData().get(249));

        // packed by an included #pragma pack: made in C++, and made in Java
        NetPacket made = MessagesApi.makePacket((short) 42);
        NetSample last = made.getSamples().get(2);
        System.out.println("packet out: " + made.getId() + " " + (char) last.getKind() + " " + last.getValue() + " "
                + Short.toUnsignedInt(last.getPort()) + " " + NetPacket.LAYOUT.byteSize());
        List<NetSample> samples = List.of(
                NetSample.builder().kind((byte) 3).value(0).port((short) 0).build(),
                NetSample.builder().kind((byte) 0).value(20.75).port((short) 0).build(),
                NetSample.builder().kind((byte) 0).value(0).port((short) 9000).build());
        NetPacket packet = NetPacket.builder().id((short) 5).samples(samples).build();
        System.out.println("packet in: " + MessagesApi.packetCheck(packet));

        // packed by attribute macros: before and after the body, on a field, a macro of macros
        UDPChannelSingle single = UDPChannelSingle.builder()
                .data(new ArrayList<>(Collections.nCopies(250, 100.0))).length(1).build();
        NetFrame frame = NetFrame.builder()
                .header(NetHeader.builder().tag((byte) 'h').length(10000).build())
                .packet(packet)
                .trailer(NetTrailer.builder().tag((byte) 't').crc(200000).build())
                .channel(single).build();
        int check = MessagesApi.frameCheck(frame, NetLoose.builder().kind((byte) 1).value(3000000).build(),
                NetCounter.builder().flag((byte) 1).count(40000000).build(),
                NetField.builder().tag((byte) 1).value(500000000).build(),
                NetBoth.builder().tag((byte) 1).value((short) 7).build());
        System.out.println("frame in: " + check + " " + NetFrame.LAYOUT.byteSize());

        // wchar_t, char16_t, char32_t fields; a struct with a long double: a handle
        System.out.println("wide: " + BuiltinTypesApi.wideLength(WideText.builder().letter('A').unit((short) 'B')
                .point(0x1F600).build()) + " " + BuiltinTypesApi.digitsOf(null));
    }
}
