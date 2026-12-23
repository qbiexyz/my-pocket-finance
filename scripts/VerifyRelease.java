import com.qbiexyz.mypocketfinance.update.*;
import java.nio.file.*;
import java.io.*;
import java.security.*;
import java.util.*;

public class VerifyRelease {
    public static void main(String[] args) throws Exception {
        GitHubReleaseClient client = new GitHubReleaseClient(new GitHubUpdateTransport());
        AppRelease release = client.check(args[0]);
        if (release == null) throw new IllegalStateException("Expected newer published release");
        try (OutputStream output = Files.newOutputStream(Path.of(args[1]))) {
            client.download(release, output, progress -> kotlin.Unit.INSTANCE);
        }
        String actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(Path.of(args[1]))));
        if (!actual.equalsIgnoreCase(release.getSha256())) throw new IllegalStateException("Readback digest mismatch");
        System.out.println("Verified live updater download: " + release.getVersion() + " | " + release.getSize() + " bytes | " + actual);
    }
}
