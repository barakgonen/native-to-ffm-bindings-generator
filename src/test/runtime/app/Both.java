import com.vendoralpha.alpha.api.AlphaApi;
import com.vendorbeta.beta.api.BetaApi;
import java.util.function.IntSupplier;

// Two vendors' bindings jars on one class path (one class loader). Their safe wrappers export the same function
// names: each API must call its own. Arguments: which vendor to call first.
public class Both {
    public static void main(String[] args) {
        if (args.length > 0 && args[0].equals("beta")) show("beta", BetaApi::version);
        show("alpha", AlphaApi::version);
        show("beta", BetaApi::version);
        fail("alpha", () -> AlphaApi.check(-1));
        fail("beta", () -> BetaApi.check(-2));
    }

    static void show(String what, IntSupplier call) {
        System.out.println(what + " version: " + call.getAsInt());
    }

    static void fail(String what, Runnable call) {
        try {
            call.run();
            System.out.println(what + " check: returned");
        } catch (RuntimeException e) {
            System.out.println(what + " check: " + e.getMessage());
        }
    }
}
