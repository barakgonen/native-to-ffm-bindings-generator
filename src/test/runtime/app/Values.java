import com.vendorvalues.values.api.ValuesApi;
import com.vendorvalues.values.runtime.Ref;
import com.vendorvalues.values.types.Cell;
import com.vendorvalues.values.types.Grid;
import com.vendorvalues.values.types.Level;
import com.vendorvalues.values.types.Mode;
import com.vendorvalues.values.types.Odd;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.List;

// Values built in Java are the values C's bytes read as: each line is "<what>: <result>", checked by runtime.sh.
public class Values {
    static String failure(Runnable r) {
        try {
            r.run();
            return "accepted";
        } catch (RuntimeException e) {
            return e.getClass().getSimpleName().replace("Exception", "");   // the log must have no "Exception"
        }
    }

    public static void main(String[] args) {
        // nothing set: the empty value, C's zero bytes
        Grid empty = Grid.builder().build();
        System.out.println("empty: " + empty.isEmpty() + " " + empty.equals(Grid.empty()) + " " + ValuesApi.gridSum(empty)
                + " " + empty.getCells() + " " + empty.getNames() + " " + empty.getCorners().size() + " "
                + empty.getOrigin() + " " + empty.getMode() + " " + empty.getLevel() + " " + empty.getLevelValue() + " "
                + empty.getSamples().address() + " " + empty.getNext() + " " + empty.getModes());

        // partly set: the rest is zero, in Java as in C
        Grid part = Grid.builder().cells(List.of(List.of(1, 2))).names(List.of("ab"))
                .corners(List.of(Cell.empty(), Cell.builder().x(3).build())).mode(Mode.MODE_ON).build();
        System.out.println("part: " + ValuesApi.gridSum(part) + " " + part.getCells() + " " + part.getNames() + " "
                + part.getModes());

        // filled by C, read back: equal to the same value built in Java with only what is not zero
        Ref<Grid> filled = new Ref<>();
        ValuesApi.gridFill(filled);
        Grid f = filled.get();
        Grid same = Grid.builder().cells(List.of(List.of(0, 1, 2), List.of(10, 11, 12)))
                .names(List.of("aA", "bB", "cC"))
                .corners(List.of(Cell.builder().x(1).y(2).build(), Cell.builder().x(3).y(4).build()))
                .origin(Cell.builder().x(5).y(6).build()).mode(Mode.MODE_ON).level(Level.LEVEL_HIGH)
                .modes(List.of(Mode.MODE_ON)).build();
        System.out.println("filled: " + f.equals(same) + " " + (f.hashCode() == same.hashCode()) + " " + f.getNames());

        // through C's bytes and back: the same values
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment c = f.toNative(arena);
            System.out.println("round trip: " + Grid.from(c).equals(f) + " "
                    + Grid.from(Grid.builder().build().toNative(arena)).equals(Grid.builder().build()) + " "
                    + Grid.from(part.toNative(arena)).equals(part));
        }

        // a field named EMPTY: empty in Java, next to the empty() method
        Odd odd = Odd.builder().empty(0.5).values(List.of(1)).build();
        System.out.println("odd: " + ValuesApi.oddSum(odd) + " " + odd.getValues() + " " + Odd.builder().build().isEmpty()
                + " " + Odd.empty().getEmpty());

        // setters: one Grid changed field by field, lists in place, then passed to C
        Grid g = new Grid();
        g.setCells(List.of(List.of(1, 2)));                  // copied, filled to 2 x 3
        g.getCells().get(1).set(2, 7);                       // in place: cells[1][2]
        g.getNames().set(0, "ab");
        g.setMode(Mode.MODE_ON);
        g.getOrigin().setX(1);                               // the nested struct, in place
        System.out.println("setters: " + ValuesApi.gridSum(g) + " " + g.getCells() + " " + g.getNames() + " " + g.getOrigin());
        System.out.println("fixed size: " + failure(() -> g.getCells().add(List.of())) + " "
                + failure(() -> g.setCells(List.of(List.of(1, 2, 3, 4)))) + " "
                + failure(() -> g.getNames().set(1, "much too long")) + " " + failure(() -> g.getCells().get(0).set(0, null)));
        g.setOrigin(null);
        g.setMode(null);
        System.out.println("null: " + g.getOrigin() + " " + g.getMode() + " " + g.getModeValue());

        // every new or empty() Grid is its own: changing one changes no other
        Grid e1 = Grid.empty();
        e1.getOrigin().setX(5);
        e1.getCells().get(0).set(0, 5);
        System.out.println("independent: " + Grid.empty().isEmpty() + " " + new Grid().getOrigin().getX() + " "
                + new Grid().getCells() + " " + e1.isEmpty());

        // copy(): nested structs and lists copied too
        Grid c = f.copy();
        c.getCells().get(0).set(0, 100);
        c.getCorners().get(0).setY(99);
        System.out.println("copy: " + f.getCells().get(0).get(0) + " " + f.getCorners().get(0).getY() + " " + c.equals(f)
                + " " + f.copy().equals(f));

        // too long: rejected, at any depth
        try {
            Grid.builder().cells(List.of(List.of(1, 2, 3, 4))).build();
            System.out.println("long: accepted");
        } catch (IllegalArgumentException e) {
            System.out.println("long: " + e.getMessage());
        }
    }
}
