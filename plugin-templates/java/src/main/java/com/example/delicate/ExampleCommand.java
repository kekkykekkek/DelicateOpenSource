package com.example.delicate;

import dev.delicate.command.Command;
import java.util.List;

/** Answers to .examplej with whatever prefix is set. */
public final class ExampleCommand extends Command {
    private final ExampleModule module;

    public ExampleCommand(ExampleModule module) {
        super("examplej", "Shows what the Java example plugin is doing", ".examplej [toggle]", "exj");
        this.module = module;
    }

    @Override
    public void execute(List<String> args) {
        if (!args.isEmpty() && args.get(0).equalsIgnoreCase("toggle")) {
            module.toggle();
            return;
        }
        chat("§5Example (Java) §7module is " + (module.getEnabled() ? "§aon" : "§coff") + "§7, " + module.ticks + " ticks since it was turned on");
    }

    /** What Tab offers after the name; the chat box keeps those starting with what is typed. */
    @Override
    public List<String> suggest(List<String> args) {
        return args.size() == 1 ? List.of("toggle") : List.of();
    }
}
