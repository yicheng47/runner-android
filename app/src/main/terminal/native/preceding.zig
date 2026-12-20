
// Companion snapshots need CSI b to repeat the host's last codepoint,
// which may differ from the final glyph written by the snapshot formatter.
export fn runner_preceding_char(terminal: Terminal, cp: i32) void {
    const wrapper = terminal orelse return;
    wrapper.terminal.previous_char = if (cp < 0) null else @intCast(cp);
}
