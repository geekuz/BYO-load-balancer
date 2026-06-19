package org.example;

import org.example.lb.Config;
import org.example.lb.LoadBalancer;

import java.io.IOException;

/**
 * Entry point for the Build-Your-Own load balancer.
 *
 * <p>Parses command-line arguments into a {@link Config}, then starts the
 * {@link LoadBalancer} accept loop (which blocks until the process exits).
 *
 * <pre>{@code
 * java -jar target/load-balancer.jar \
 *     --port 8080 \
 *     --backends localhost:8081,localhost:8082 \
 *     --health-path /health \
 *     --health-interval 10
 * }</pre>
 */
public final class Main {

    public static void main(String[] args) {
        if (args.length == 0 || isHelp(args[0])) {
            printUsage();
            return;
        }

        final Config config;
        try {
            config = Config.parse(args);
        } catch (RuntimeException e) {
            System.err.println("Configuration error: " + e.getMessage());
            System.err.println();
            printUsage();
            System.exit(2);
            return;
        }

        try {
            new LoadBalancer(config).start();
        } catch (IOException e) {
            System.err.println("Failed to start load balancer: " + e.getMessage());
            System.exit(1);
        }
    }

    private static boolean isHelp(String arg) {
        return arg.equals("-h") || arg.equals("--help");
    }

    private static void printUsage() {
        System.out.println("""
                Usage: java -jar load-balancer.jar [options]

                Options:
                  --port <n>                Port to listen on (default 8080)
                  --backends host:port,...  Comma-separated list of backend servers
                  --backend host:port       Add a single backend (repeatable)
                  --health-path <path>      Path probed by health checks (default "/")
                  --health-interval <sec>   Seconds between health checks (default 10)
                  --connect-timeout <ms>    Backend connect timeout (default 2000)
                  --health-timeout <ms>     Health-check request timeout (default 2000)
                  -h, --help                Show this help

                Example:
                  java -jar load-balancer.jar \\
                      --port 8080 \\
                      --backends localhost:8081,localhost:8082 \\
                      --health-path /health --health-interval 10
                """);
    }
}
