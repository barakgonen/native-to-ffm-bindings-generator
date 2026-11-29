import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;

// An application server: one web application per class loader, each with its own copy of a bindings jar (the
// arguments), in one JVM, as a redeploy or two applications side by side do.
public class TwoLoaders {
    public static void main(String[] jars) throws Exception {
        ClassLoader[] loaders = new ClassLoader[jars.length];
        for (int i = 0; i < jars.length; i++) {
            loaders[i] = new URLClassLoader(new URL[]{Path.of("app-classes").toUri().toURL(), Path.of(jars[i]).toUri().toURL()}, null);
            System.out.println("application " + (i + 1) + " (" + Path.of(jars[i]).getFileName() + "): " + probe(loaders[i]));
        }
        for (int i = 0; i < jars.length; i++) {             // the first one still works after the others loaded
            System.out.println("application " + (i + 1) + " again: " + probe(loaders[i]));
        }
    }

    static String probe(ClassLoader loader) throws Exception {
        return (String) Class.forName("Probe", true, loader).getMethod("run").invoke(null);
    }
}
