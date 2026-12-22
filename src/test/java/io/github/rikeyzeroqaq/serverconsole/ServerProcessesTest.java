package io.github.rikeyzeroqaq.serverconsole;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerProcessesTest {
    @Test
    void recognizesJavaExecutablesByCommandPath() {
        assertTrue(ServerProcesses.isJavaCommand("/usr/bin/java", ""));
        assertTrue(ServerProcesses.isJavaCommand("c:\\program files\\java\\jdk-17\\bin\\javaw.exe", ""));
        assertTrue(ServerProcesses.isJavaCommand("java.exe", ""));
    }

    @Test
    void recognizesJavaFromCommandLineTokens() {
        assertTrue(ServerProcesses.isJavaCommand("cmd.exe",
                "\"c:\\program files\\java\\jdk-17\\bin\\java.exe\" @user_jvm_args.txt"));
        assertFalse(ServerProcesses.isJavaCommand("notepad.exe", "notepad.exe notes.txt"));
        assertFalse(ServerProcesses.isJavaCommand("", ""));
    }
}
