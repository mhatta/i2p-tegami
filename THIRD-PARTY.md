# Software of others in the packages

I2P-Tegami is under the GPL, version 3 or later (LICENSE). Its packages also
carry these, unmodified, from Maven Central:

## Bouncy Castle

`bcprov-jdk18on`, in the plugin, the node and the Android app.
https://www.bouncycastle.org

MIT License

Copyright (c) 2000-2026 The Legion of the Bouncy Castle Inc.
(https://www.bouncycastle.org).

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.

## I2P core library

`i2p`, in the node and the Android app; the plugin uses the router's own.
https://i2p.net/

Its parts are under several free licences, among them public domain
dedications, BSD, MIT and Apache-2.0. They are listed in `LICENSE.txt` and
`licenses/` of its source, https://github.com/i2p/i2p.i2p. It comes without
any warranty.

## Java runtime

Only in the packages named after a system, such as
`tegami-node-VERSION-windows-x64.zip`: a runtime cut down from the JDK that
built the package, Eclipse Temurin (https://adoptium.net/) in the published
ones. It is under the GPL, version 2, with the Classpath Exception; its
licences are in `runtime/legal/`, its source is at
https://github.com/adoptium/jdk21u.
