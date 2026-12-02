import com.vendorarrays.shop.api.ShopApi;
import com.vendorarrays.shop.runtime.NativeArray;
import com.vendorarrays.shop.runtime.Ref;
import com.vendorarrays.shop.types.Orange;
import java.lang.foreign.Arena;

// Only the parameters providerArrayParameters names are arrays: each function of runtime/arrays/shop.cpp reads as
// many oranges as C says, and Java passes as many. Prints "<what>: <result>" lines, checked by runtime.sh.
public class ShopArrays {
    static Orange orange(int id, double weight) {
        return Orange.builder().id(id).weight(weight).build();
    }

    public static void main(String[] args) {
        try (Arena arena = Arena.ofConfined()) {
            // named (updateStore.oranges=CAP): an array of 4, written back by C
            NativeArray<Orange> store = Orange.allocateArray(arena, 4);
            for (int i = 0; i < 4; i++) store.set(i, orange(i + 1, 0.25));
            System.out.println("updateStore: " + ShopApi.updateStore(store, 10) + " " + store.get(3).getWeight());

            // one element changed in place with its setters; get() gives a copy
            store.update(0, o -> o.setId(9));
            Orange copy = store.get(1);
            copy.setId(50);
            System.out.println("update: " + store.get(0).getId() + " " + store.get(1).getId() + " "
                    + ShopApi.updateStore(store, 0));

            // the same name, not named: one orange each
            System.out.println("addOrange: " + ShopApi.addOrange(orange(7, 0.5)));
            Ref<Orange> one = new Ref<>(orange(8, 1));
            System.out.println("restock: " + ShopApi.restock(one, 2) + " " + one.get().getWeight());

            // *.stock=SHELF: an array of 2 in both functions
            NativeArray<Orange> shelf = Orange.allocateArray(arena, 2);
            shelf.set(0, orange(1, 0));
            shelf.set(1, orange(2, 0));
            System.out.println("shelve: " + ShopApi.shelve(shelf) + " " + ShopApi.unshelve(shelf));

            // declared Orange recent[CAP] by the header: an array without being named
            NativeArray<Orange> recent = Orange.allocateArray(arena, 4);
            recent.set(3, orange(4, 0));
            System.out.println("lastFour: " + ShopApi.lastFour(recent));

            // fill.items (no namespace) and shop::total.values (with it)
            NativeArray<Orange> items = Orange.allocateArray(arena, 4);
            System.out.println("fill: " + ShopApi.fill(items) + " " + items.get(3));
            System.out.println("total: " + ShopApi.total(new int[]{1, 2, 3}));

            // too short for what C reads: refused before the call
            try {
                ShopApi.updateStore(Orange.allocateArray(arena, 1), 0);
            } catch (IllegalArgumentException e) {
                System.out.println("short: " + e.getMessage());
            }

            // by value, not a pointer, a string: never arrays
            System.out.println("mix: " + ShopApi.mix(orange(1, 0.5), orange(2, 0.25)) + "; count: " + ShopApi.count(21)
                    + "; name: " + ShopApi.name("navel"));
        }
    }
}
