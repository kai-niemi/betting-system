package se.cloudneutral.betting.client.command;

import java.io.PrintWriter;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.OperatingSystemMXBean;
import java.lang.management.RuntimeMXBean;
import java.lang.management.ThreadMXBean;
import java.util.Arrays;

import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.shell.core.command.annotation.Command;
import org.springframework.stereotype.Component;

import ch.qos.logback.classic.Level;

import se.cloudneutral.betting.client.support.AnsiPrintWriter;

@Component
public class AdminCommand extends AbstractShellCommand {
    @Autowired
    private ConfigurableApplicationContext applicationContext;

    @Command(description = "Exit the shell",
            group = CommandGroups.ADMIN,
            name = {"quit"},
            alias = {"q"})
    public void quit(CommandContext ctx) {
        ctx.outputWriter().println("Quitting");
        SpringApplication.exit(applicationContext, () -> 0);
        System.exit(0);
    }

    @Command(description = "Show system information",
            group = CommandGroups.ADMIN,
            name = {"system-info"},
            alias = {"si"})
    public void systemInfo(CommandContext ctx) {
        OperatingSystemMXBean os = ManagementFactory.getOperatingSystemMXBean();

        PrintWriter pw = AnsiPrintWriter.wrap(ctx.outputWriter());
        pw.println("#(bright_white)>> OS#(default)");
        pw.println(" Arch: %s | OS: %s | Version: %s".formatted(os.getArch(), os.getName(), os.getVersion()));
        pw.println(" Available processors: %d".formatted(os.getAvailableProcessors()));
        pw.println(" Load avg: %f".formatted(os.getSystemLoadAverage()));

        RuntimeMXBean r = ManagementFactory.getRuntimeMXBean();
        pw.println("#(bright_white)>> Runtime#(default)");
        pw.println(" Uptime: %s".formatted(r.getUptime()));
        pw.println(
                " VM name: %s | Vendor: %s | Version: %s".formatted(r.getVmName(), r.getVmVendor(), r.getVmVersion()));

        ThreadMXBean t = ManagementFactory.getThreadMXBean();
        pw.println("#(bright_white)>> Threads#(default)");
        pw.println(" CPU time: %d".formatted(t.getCurrentThreadCpuTime()));
        pw.println(" User time: %d".formatted(t.getCurrentThreadUserTime()));
        pw.println(" Peak threads: %d".formatted(t.getPeakThreadCount()));
        pw.println(" Thread #: %d".formatted(t.getThreadCount()));
        pw.println(" Total started threads: %d".formatted(t.getTotalStartedThreadCount()));

        Arrays.stream(t.getAllThreadIds()).sequential().forEach(value -> {
            pw.println(" Thread (%d): %s %s".formatted(value,
                    t.getThreadInfo(value).getThreadName(),
                    t.getThreadInfo(value).getThreadState().toString()
            ));
        });

        MemoryMXBean m = ManagementFactory.getMemoryMXBean();
        pw.println("#(bright_white)>> Memory#(default)");
        pw.println(" Heap: %s".formatted(m.getHeapMemoryUsage().toString()));
        pw.println(" Non-heap: %s".formatted(m.getNonHeapMemoryUsage().toString()));
    }

    public static final String TRACE_LOGGER = "se.cloudneutral.betting";

    @Command(name = {"log-levels"},
            alias = "ll",
            description = "Cycle log levels",
            group = CommandGroups.ADMIN)
    public void cycleLogLevels() {
        cycleLevel(TRACE_LOGGER, Level.TRACE, Level.DEBUG, Level.INFO, Level.WARN, Level.ERROR);
    }

    private void cycleLevel(String name, Level l1, Level l2, Level l3, Level l4, Level l5) {
        ch.qos.logback.classic.LoggerContext loggerContext = (ch.qos.logback.classic.LoggerContext) LoggerFactory
                .getILoggerFactory();
        ch.qos.logback.classic.Logger logger = loggerContext.getLogger(name);
        if (logger.getEffectiveLevel().isGreaterOrEqual(l5)) {
            logger.setLevel(l1);
        } else if (logger.getEffectiveLevel().isGreaterOrEqual(l4)) {
            logger.setLevel(l5);
        } else if (logger.getEffectiveLevel().isGreaterOrEqual(l3)) {
            logger.setLevel(l4);
        } else if (logger.getEffectiveLevel().isGreaterOrEqual(l2)) {
            logger.setLevel(l3);
        } else if (logger.getEffectiveLevel().isGreaterOrEqual(l1)) {
            logger.setLevel(l2);
        }

        if (logger.getEffectiveLevel().equals(Level.ERROR)) {
            logger.error("Log level for '%s' is %s".formatted(name, logger.getLevel()));
        } else if (logger.getEffectiveLevel().equals(Level.WARN)) {
            logger.warn("Log level for '%s' is %s".formatted(name, logger.getLevel()));
        } else if (logger.getEffectiveLevel().equals(Level.INFO)) {
            logger.info("Log level for '%s' is %s".formatted(name, logger.getLevel()));
        } else if (logger.getEffectiveLevel().equals(Level.DEBUG)) {
            logger.debug("Log level for '%s' is %s".formatted(name, logger.getLevel()));
        } else if (logger.getEffectiveLevel().equals(Level.TRACE)) {
            logger.trace("Log level for '%s' is %s".formatted(name, logger.getLevel()));
        }
    }
}
