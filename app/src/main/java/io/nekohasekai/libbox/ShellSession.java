package io.nekohasekai.libbox;

// Hand-mirrored binding for the sing-box v1.14.7 Libbox API; see
// Libbox.java header.

public interface ShellSession {
    int masterFD();

    void resize(int rows, int cols);

    void signal(int signal);

    int waitExit();

    void close();
}
