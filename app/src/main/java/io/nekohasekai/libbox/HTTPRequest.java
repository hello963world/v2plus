package io.nekohasekai.libbox;

/* loaded from: classes.dex */
public interface HTTPRequest {
    HTTPResponse execute();

    void randomUserAgent();

    void setContent(byte[] bArr);

    void setContentString(String str);

    void setHeader(String str, String str2);

    void setMethod(String str);

    void setURL(String str);

    void setUserAgent(String str);
}
