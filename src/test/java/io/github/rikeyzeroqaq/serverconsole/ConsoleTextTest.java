package io.github.rikeyzeroqaq.serverconsole;

import org.junit.jupiter.api.Test;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ConsoleTextTest {
    @Test
    void decodesUtf8() {
        byte[] bytes = "Done (13.297s)! 服务器已启动".getBytes(StandardCharsets.UTF_8);
        assertEquals("Done (13.297s)! 服务器已启动", ConsoleText.decode(bytes));
    }

    @Test
    void fallsBackToGb18030WhenBytesAreNotUtf8() {
        byte[] bytes = {(byte) 0xD6, (byte) 0xD0, (byte) 0xCE, (byte) 0xC4};
        assertEquals("中文", ConsoleText.decode(bytes));
        assertEquals("中文", new String(bytes, Charset.forName("GB18030")));
    }

    @Test
    void removesAnsiSequencesCarriageReturnsAndNul() {
        assertEquals("Done (1.0s)!", ConsoleText.clean("\u001B[32mDone (1.0s)!\u001B[0m\r\u0000"));
    }

    @Test
    void nullBecomesEmptyString() {
        assertEquals("", ConsoleText.clean(null));
    }
}
