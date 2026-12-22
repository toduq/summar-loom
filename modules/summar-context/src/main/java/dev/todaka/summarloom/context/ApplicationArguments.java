package dev.todaka.summarloom.context;

import java.util.List;

/** The command line arguments. Can be injected into any bean. */
public record ApplicationArguments(List<String> sourceArgs) {

    /** Returns the arguments that are not options of the form {@code --name=value}. */
    public List<String> getNonOptionArgs() {
        return sourceArgs.stream().filter(arg -> !arg.startsWith("--")).toList();
    }
}
