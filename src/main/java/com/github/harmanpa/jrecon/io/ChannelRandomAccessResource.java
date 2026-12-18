/*
 * The MIT License
 *
 * Copyright 2014 CyDesign Limited
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 * THE SOFTWARE.
 */
package com.github.harmanpa.jrecon.io;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * A resource over a {@link SeekableByteChannel}, such as a file opened from a
 * {@link Path} (read-only). Reads from a {@link FileChannel} are positional,
 * so several threads can read at once; other channels are read under a lock.
 */
public class ChannelRandomAccessResource implements RandomAccessResource {

    private static final long serialVersionUID = 1L;
    private final transient SeekableByteChannel channel;
    private final boolean writable;

    /** Opens a file read-only. */
    public ChannelRandomAccessResource(Path path) throws IOException {
        this(Files.newByteChannel(path, StandardOpenOption.READ), false);
    }

    /**
     * @param channel the channel, closed with this resource
     * @param writable whether {@link #write} may be used (the channel must
     * have been opened for writing)
     */
    public ChannelRandomAccessResource(SeekableByteChannel channel, boolean writable) {
        this.channel = channel;
        this.writable = writable;
    }

    @Override
    public boolean canWrite() {
        return writable;
    }

    @Override
    public int read(long location, byte[] bytes) throws IOException {
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        if (channel instanceof FileChannel) {
            FileChannel file = (FileChannel) channel;
            while (buffer.hasRemaining()) {
                if (file.read(buffer, location + buffer.position()) < 0) {
                    break;
                }
            }
        } else {
            synchronized (channel) {
                channel.position(location);
                while (buffer.hasRemaining()) {
                    if (channel.read(buffer) < 0) {
                        break;
                    }
                }
            }
        }
        return buffer.position();
    }

    @Override
    public void write(long location, byte[] bytes) throws IOException {
        if (!writable) {
            throw new IOException("Resource opened read-only");
        }
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        synchronized (channel) {
            channel.position(location);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
        }
    }

    @Override
    public long size() throws IOException {
        return channel.size();
    }

    @Override
    public void close() throws IOException {
        channel.close();
    }
}
