import com.vendoralpha.alpha.api.AlphaApi;

// Run in a class loader of its own, with one alpha bindings jar (see TwoLoaders).
public class Probe {
    public static String run() {
        try {
            return "version " + AlphaApi.version();
        } catch (Throwable t) {
            return t.getClass().getSimpleName() + ": " + t.getMessage();
        }
    }
}
