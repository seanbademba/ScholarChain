import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

class LocalTlsProbe {
    public static void main(String[] args) throws Exception {
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        var request = HttpRequest.newBuilder(URI.create(args[0]))
                .timeout(Duration.ofSeconds(5)).GET().build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200 || !response.body().strip().equals("ok")) {
            throw new IllegalStateException("Unexpected emulator health response");
        }
        System.out.println("Java " + Runtime.version() + " HTTPS " + response.statusCode()
                + " " + response.sslSession().orElseThrow().getProtocol() + " " + response.body().strip());
    }
}
