---
name: rust-cli
description: "Rust command-line tools: clap arguments, config precedence (flag, env, file), stdin and stdout, exit codes, broken pipes, child processes, and testing the built binary."
---

# Build predictable commands and process pipelines

Start with a realistic shell invocation. Record the expected stdout bytes, stderr, exit status and filesystem changes. Preserve existing script behavior, including ordering and newline conventions.

## Input and configuration

Parse arguments once at the edge. For new settings, document precedence such as explicit flag > environment > file > default when consistent with the project. Preserve the difference between absent, empty and false. Reject a malformed explicit value instead of falling through. Keep paths as PathBuf or OsString when they need not be UTF-8. Resolve relative paths against the documented base.

Separate argument parsing from execution. Pass a reader and writer into stream processing where it helps testing. Stream large inputs and bound individual records. A line iterator can still allocate a single enormous line. Decide how invalid encoding and partial records are reported.

## Output and lifecycle

- Keep machine output on stdout and progress on stderr. Disable terminal controls when redirected as appropriate. Handle write and final flush errors. For filter-style commands define whether a downstream broken pipe is ordinary early completion.
- Offer `-v`/`-vv` and `-q`, mapped to log levels, with `RUST_LOG` overriding them. Diagnostics go through `tracing` to stderr. Errors print the full cause chain once, with no backtrace unless `RUST_BACKTRACE` is set.
- Return an exit status from the outer layer. Calling process::exit deep inside skips destructors. Finish important writes explicitly. Preserve cancellation and child failure semantics.
- Spawn commands with separate arguments and an explicit working directory where needed. Avoid constructing a shell command from input. Close piped stdin when done, drain stdout and stderr concurrently for verbose children, bound retained output and wait for termination. Dropping a child handle may leave the process running.

## Test

Launch the built binary from a temporary directory. In Cargo integration tests use the appropriate CARGO_BIN_EXE_<name> variable. Control the child environment without mutating global state in parallel tests. Assert exact stdout, useful stderr, status and resulting files. Include invalid arguments, missing files, redirected output, spaces in paths and a failing child where relevant.
