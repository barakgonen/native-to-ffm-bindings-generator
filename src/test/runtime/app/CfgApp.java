import com.vendorcfgread.cfgread.api.CfgreadApi;
import com.vendorcfgread.cfgread.runtime.AdditionalFiles;
import com.vendorcfgread.cfgread.runtime.NativeLibraries;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

// A provider that reads its configuration from the working directory, by a relative path: the additional files
// copied there (or not), in each way. Prints "<mode>: ..." lines, checked by runtime.sh; runs in its own folder.
public class CfgApp {
    public static void main(String[] args) throws Exception {
        String mode = args[0];
        Path here = Path.of("").toAbsolutePath();
        switch (mode) {
            case "copy" -> {
                List<Path> copied = AdditionalFiles.copyTo(Path.of(""));    // the working directory
                System.out.println("copied: " + copied.stream().map(p -> here.relativize(p).toString()).toList()
                        + ", loaded " + NativeLibraries.isLoaded());
            }
            case "keep" -> {
                Files.writeString(Path.of("settings.cfg"), "7\n");          // the site's own
                AdditionalFiles.copyTo(Path.of(""), AdditionalFiles.IfExists.KEEP);
            }
            case "replace" -> {
                Files.writeString(Path.of("settings.cfg"), "7\n");
                AdditionalFiles.copyTo(Path.of(""), AdditionalFiles.IfExists.REPLACE);
            }
            case "some" -> {
                List<Path> copied = AdditionalFiles.copyTo(Path.of("conf"), AdditionalFiles.IfExists.REPLACE, "tables/a.txt");
                System.out.println("some: " + copied.stream().map(p -> here.relativize(p).toString()).toList() + " "
                        + Files.readString(copied.getFirst()).strip() + ", settings.cfg there: "
                        + Files.exists(Path.of("conf/settings.cfg")));
            }
            case "unknown" -> {
                try {
                    AdditionalFiles.copyTo(Path.of(""), AdditionalFiles.IfExists.REPLACE, "nope.cfg");
                } catch (IllegalArgumentException e) {
                    System.out.println("unknown: " + e.getMessage());
                }
            }
            default -> { }                                                  // none; the variable (set by runtime.sh)
        }
        System.out.println(mode + ": at load " + CfgreadApi.configAtLoad() + ", now " + CfgreadApi.configValue()
                + ", table " + CfgreadApi.tableValue() + " (" + AdditionalFiles.DIRECTORY_VARIABLE + ")");
    }
}
