/*
 * The MIT License
 *
 * Copyright 2014 CyDesign Limited
 * Copyright (c) 2026 CAE Tech Limited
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
package io.github.reconformat.recon.io;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.RandomAccessFile;

/**
 *
 * @author pete
 */
public class FileRandomAccessResource implements RandomAccessResource {

    private final RandomAccessFile file;
    private final boolean canWrite;

    public FileRandomAccessResource(File file) throws FileNotFoundException {
        this.canWrite = file.canWrite();
        this.file = new RandomAccessFile(file, canWrite ? "rw" : "r");
    }

    @Override
    public boolean canWrite() {
        return canWrite;
    }

    @Override
    public int read(long location, byte[] bytes) throws IOException {
        // RandomAccessFile.read may return fewer bytes than asked for
        this.file.seek(location);
        int total = 0;
        while (total < bytes.length) {
            int n = this.file.read(bytes, total, bytes.length - total);
            if (n < 0) {
                break;
            }
            total += n;
        }
        return total;
    }

    @Override
    public long size() throws IOException {
        return this.file.length();
    }

    @Override
    public void write(long location, byte[] bytes) throws IOException {
        this.file.seek(location);
        this.file.write(bytes);
    }

    @Override
    public void close() throws IOException {
        this.file.close();
    }

}
