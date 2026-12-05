package io.github.lnyocly.ai4j.plugin.channel.feishu;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Pure Java 8 protobuf wire encoder/decoder for Feishu Long-Connection {@code pbbp2.Frame} messages.
 *
 * <p>Implements the exact {@code pbbp2} schema without requiring a runtime protobuf library dependency:</p>
 * <pre>
 * message Header {
 *   string key = 1;
 *   string value = 2;
 * }
 * message Frame {
 *   uint64 SeqID = 1;
 *   uint64 LogID = 2;
 *   int32 service = 3;
 *   int32 method = 4; // 0 = CONTROL, 1 = DATA
 *   repeated Header headers = 5;
 *   string payload_encoding = 6;
 *   string payload_type = 7;
 *   bytes payload = 8;
 *   string LogIDNew = 9;
 * }
 * </pre>
 */
public final class FeishuPbbp2Frame {

    public static final int METHOD_CONTROL = 0;
    public static final int METHOD_DATA = 1;

    private static final int WIRE_VARINT = 0;
    private static final int WIRE_64BIT = 1;
    private static final int WIRE_LENGTH_DELIMITED = 2;
    private static final int WIRE_32BIT = 5;

    private long seqId;
    private long logId;
    private int service;
    private int method;
    private final List<Header> headers = new ArrayList<Header>();
    private String payloadEncoding;
    private String payloadType;
    private byte[] payload;
    private String logIdNew;

    public long getSeqId() {
        return seqId;
    }

    public FeishuPbbp2Frame setSeqId(long seqId) {
        this.seqId = seqId;
        return this;
    }

    public long getLogId() {
        return logId;
    }

    public FeishuPbbp2Frame setLogId(long logId) {
        this.logId = logId;
        return this;
    }

    public int getService() {
        return service;
    }

    public FeishuPbbp2Frame setService(int service) {
        this.service = service;
        return this;
    }

    public int getMethod() {
        return method;
    }

    public FeishuPbbp2Frame setMethod(int method) {
        this.method = method;
        return this;
    }

    public List<Header> getHeaders() {
        return Collections.unmodifiableList(headers);
    }

    public FeishuPbbp2Frame addHeader(String key, String value) {
        if (key != null) {
            headers.add(new Header(key, value == null ? "" : value));
        }
        return this;
    }

    public String getHeader(String key) {
        if (key == null) {
            return null;
        }
        for (Header header : headers) {
            if (key.equals(header.getKey())) {
                return header.getValue();
            }
        }
        return null;
    }

    public String getPayloadEncoding() {
        return payloadEncoding;
    }

    public FeishuPbbp2Frame setPayloadEncoding(String payloadEncoding) {
        this.payloadEncoding = payloadEncoding;
        return this;
    }

    public String getPayloadType() {
        return payloadType;
    }

    public FeishuPbbp2Frame setPayloadType(String payloadType) {
        this.payloadType = payloadType;
        return this;
    }

    public byte[] getPayload() {
        if (payload == null) {
            return null;
        }
        byte[] copy = new byte[payload.length];
        System.arraycopy(payload, 0, copy, 0, payload.length);
        return copy;
    }

    public FeishuPbbp2Frame setPayload(byte[] payload) {
        if (payload == null) {
            this.payload = null;
        } else {
            this.payload = new byte[payload.length];
            System.arraycopy(payload, 0, this.payload, 0, payload.length);
        }
        return this;
    }

    public String getPayloadUtf8() {
        if (payload == null || payload.length == 0) {
            return "";
        }
        return new String(payload, StandardCharsets.UTF_8);
    }

    public String getLogIdNew() {
        return logIdNew;
    }

    public FeishuPbbp2Frame setLogIdNew(String logIdNew) {
        this.logIdNew = logIdNew;
        return this;
    }

    public FeishuPbbp2Frame copyMetadata() {
        FeishuPbbp2Frame copy = new FeishuPbbp2Frame();
        copy.seqId = this.seqId;
        copy.logId = this.logId;
        copy.service = this.service;
        copy.method = this.method;
        for (Header header : this.headers) {
            copy.headers.add(new Header(header.getKey(), header.getValue()));
        }
        copy.payloadEncoding = this.payloadEncoding;
        copy.payloadType = this.payloadType;
        copy.logIdNew = this.logIdNew;
        return copy;
    }

    public static FeishuPbbp2Frame pingFrame(int serviceId) {
        return new FeishuPbbp2Frame()
                .setService(serviceId)
                .setMethod(METHOD_CONTROL)
                .addHeader("type", "ping");
    }

    public byte[] toByteArray() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (seqId != 0L) {
            writeTag(out, 1, WIRE_VARINT);
            writeVarint64(out, seqId);
        }
        if (logId != 0L) {
            writeTag(out, 2, WIRE_VARINT);
            writeVarint64(out, logId);
        }
        if (service != 0) {
            writeTag(out, 3, WIRE_VARINT);
            writeVarint64(out, service);
        }
        if (method != 0) {
            writeTag(out, 4, WIRE_VARINT);
            writeVarint64(out, method);
        }
        for (Header header : headers) {
            byte[] headerBytes = encodeHeader(header);
            writeTag(out, 5, WIRE_LENGTH_DELIMITED);
            writeVarint64(out, headerBytes.length);
            out.write(headerBytes, 0, headerBytes.length);
        }
        if (payloadEncoding != null && !payloadEncoding.isEmpty()) {
            writeString(out, 6, payloadEncoding);
        }
        if (payloadType != null && !payloadType.isEmpty()) {
            writeString(out, 7, payloadType);
        }
        if (payload != null && payload.length > 0) {
            writeTag(out, 8, WIRE_LENGTH_DELIMITED);
            writeVarint64(out, payload.length);
            out.write(payload, 0, payload.length);
        }
        if (logIdNew != null && !logIdNew.isEmpty()) {
            writeString(out, 9, logIdNew);
        }
        return out.toByteArray();
    }

    public static FeishuPbbp2Frame parseFrom(byte[] bytes) throws IOException {
        if (bytes == null) {
            throw new IOException("pbbp2 frame bytes must not be null");
        }
        FeishuPbbp2Frame frame = new FeishuPbbp2Frame();
        Cursor cursor = new Cursor(bytes, 0, bytes.length);
        while (cursor.hasRemaining()) {
            long tag = cursor.readVarint64();
            int fieldNumber = (int) (tag >>> 3);
            int wireType = (int) (tag & 0x7L);
            switch (fieldNumber) {
                case 1:
                    expectWireType(wireType, WIRE_VARINT, "SeqID");
                    frame.seqId = cursor.readVarint64();
                    break;
                case 2:
                    expectWireType(wireType, WIRE_VARINT, "LogID");
                    frame.logId = cursor.readVarint64();
                    break;
                case 3:
                    expectWireType(wireType, WIRE_VARINT, "service");
                    frame.service = (int) cursor.readVarint64();
                    break;
                case 4:
                    expectWireType(wireType, WIRE_VARINT, "method");
                    frame.method = (int) cursor.readVarint64();
                    break;
                case 5:
                    expectWireType(wireType, WIRE_LENGTH_DELIMITED, "headers");
                    byte[] headerBytes = cursor.readLengthDelimited();
                    frame.headers.add(decodeHeader(headerBytes));
                    break;
                case 6:
                    expectWireType(wireType, WIRE_LENGTH_DELIMITED, "payload_encoding");
                    frame.payloadEncoding = new String(cursor.readLengthDelimited(), StandardCharsets.UTF_8);
                    break;
                case 7:
                    expectWireType(wireType, WIRE_LENGTH_DELIMITED, "payload_type");
                    frame.payloadType = new String(cursor.readLengthDelimited(), StandardCharsets.UTF_8);
                    break;
                case 8:
                    expectWireType(wireType, WIRE_LENGTH_DELIMITED, "payload");
                    frame.payload = cursor.readLengthDelimited();
                    break;
                case 9:
                    expectWireType(wireType, WIRE_LENGTH_DELIMITED, "LogIDNew");
                    frame.logIdNew = new String(cursor.readLengthDelimited(), StandardCharsets.UTF_8);
                    break;
                default:
                    cursor.skipField(wireType);
                    break;
            }
        }
        return frame;
    }

    private static byte[] encodeHeader(Header header) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (header.key != null && !header.key.isEmpty()) {
            writeString(out, 1, header.key);
        }
        if (header.value != null && !header.value.isEmpty()) {
            writeString(out, 2, header.value);
        }
        return out.toByteArray();
    }

    private static Header decodeHeader(byte[] bytes) throws IOException {
        String key = "";
        String value = "";
        Cursor cursor = new Cursor(bytes, 0, bytes.length);
        while (cursor.hasRemaining()) {
            long tag = cursor.readVarint64();
            int fieldNumber = (int) (tag >>> 3);
            int wireType = (int) (tag & 0x7L);
            if (fieldNumber == 1) {
                expectWireType(wireType, WIRE_LENGTH_DELIMITED, "Header.key");
                key = new String(cursor.readLengthDelimited(), StandardCharsets.UTF_8);
            } else if (fieldNumber == 2) {
                expectWireType(wireType, WIRE_LENGTH_DELIMITED, "Header.value");
                value = new String(cursor.readLengthDelimited(), StandardCharsets.UTF_8);
            } else {
                cursor.skipField(wireType);
            }
        }
        return new Header(key, value);
    }

    private static void writeTag(ByteArrayOutputStream out, int fieldNumber, int wireType) {
        writeVarint64(out, ((long) fieldNumber << 3) | (long) wireType);
    }

    private static void writeString(ByteArrayOutputStream out, int fieldNumber, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        writeTag(out, fieldNumber, WIRE_LENGTH_DELIMITED);
        writeVarint64(out, bytes.length);
        out.write(bytes, 0, bytes.length);
    }

    private static void writeVarint64(ByteArrayOutputStream out, long value) {
        long v = value;
        while ((v & ~0x7FL) != 0L) {
            out.write((int) ((v & 0x7FL) | 0x80L));
            v >>>= 7;
        }
        out.write((int) v);
    }

    private static void expectWireType(int actual, int expected, String fieldName) throws IOException {
        if (actual != expected) {
            throw new IOException("Unexpected protobuf wire type " + actual + " for field " + fieldName);
        }
    }

    public static final class Header {
        private final String key;
        private final String value;

        public Header(String key, String value) {
            this.key = key == null ? "" : key;
            this.value = value == null ? "" : value;
        }

        public String getKey() {
            return key;
        }

        public String getValue() {
            return value;
        }
    }

    private static final class Cursor {
        private final byte[] buf;
        private final int limit;
        private int pos;

        private Cursor(byte[] buf, int offset, int length) {
            this.buf = buf;
            this.pos = offset;
            this.limit = offset + length;
        }

        private boolean hasRemaining() {
            return pos < limit;
        }

        private long readVarint64() throws IOException {
            long result = 0L;
            int shift = 0;
            while (shift < 64) {
                if (pos >= limit) {
                    throw new IOException("Truncated protobuf varint");
                }
                byte b = buf[pos++];
                result |= (long) (b & 0x7F) << shift;
                if ((b & 0x80) == 0) {
                    return result;
                }
                shift += 7;
            }
            throw new IOException("Malformed protobuf varint (> 64 bits)");
        }

        private byte[] readLengthDelimited() throws IOException {
            long lenLong = readVarint64();
            if (lenLong < 0L || lenLong > (long) (limit - pos)) {
                throw new IOException("Invalid protobuf length-delimited field length: " + lenLong);
            }
            int len = (int) lenLong;
            byte[] slice = new byte[len];
            System.arraycopy(buf, pos, slice, 0, len);
            pos += len;
            return slice;
        }

        private void skipField(int wireType) throws IOException {
            switch (wireType) {
                case WIRE_VARINT:
                    readVarint64();
                    break;
                case WIRE_64BIT:
                    skipBytes(8);
                    break;
                case WIRE_LENGTH_DELIMITED:
                    readLengthDelimited();
                    break;
                case WIRE_32BIT:
                    skipBytes(4);
                    break;
                default:
                    throw new IOException("Unsupported protobuf wire type: " + wireType);
            }
        }

        private void skipBytes(int count) throws IOException {
            if (count < 0 || count > limit - pos) {
                throw new IOException("Truncated protobuf field");
            }
            pos += count;
        }
    }
}
