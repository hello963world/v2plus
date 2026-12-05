package io.nekohasekai.libbox;

/* loaded from: classes.dex */
public interface HTTPResponse {
    byte[] getContent();

    String getContentString();

    void writeTo(String str);
}
