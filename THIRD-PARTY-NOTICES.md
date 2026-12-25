# Third-party notices

PolkuSync is licensed under the MIT License (see `LICENSE`). Parts of it are
based on the work of others.

## harbour-suuntosync

https://github.com/jarnose/harbour-suuntosync (MIT License)

The Bluetooth protocol ("Whiteboard" framing, handshake, logbook paths), the
SBEM container format, the layout of the FIT export and the table of activity
types were learned and in part ported from this project. Files that derive
from it say so in their header: `src/suunto/whiteboard.py`, `sbem.py`,
`fit.py`, `activities.py`, `ble.py` and their Kotlin counterparts in
`android/core/src/main/kotlin/polkusync/core/` (`Frames.kt`, `Whiteboard.kt`,
`Sbem.kt`, `Fit.kt`, `Activities.kt`).

The health data of the app also rests on it: the resource paths, the request
with a time cursor, and the layout of the ten-minute activity blocks and of
the recovery records come from its documentation and decoders
(`docs/watch-push-resources.md`, `src/ble/activitydecoder.*`,
`src/ble/recoverydecoder.*`) and are ported in `Health.kt` and `HealthSync.kt`.
One test in `HealthTest.kt` uses a watch reply quoted in its tests.

Reading sleep rests on it as well: the sequence that makes the watch render a
file, reads it and deletes it again (`SleepSync.kt`, after
`fetchTimelineFile` in `src/ble/mdswhiteboardclient.cpp`), and the meaning of
the chunk ids in that file (`Sleep.kt`, after `src/ble/sleepdecoder.*`). Both
were then checked against the vendor app's traffic and the file of the test
watch.

The GPS assistance data (`Gnss.kt`) follows its description of the upload to
a Suunto 9 Baro in `docs/watch-push-resources.md`: the resource paths, the
chunked byte-array parameter and the address the file is downloaded from. The
same sequence was then observed with the vendor app on the test watch.

```
MIT License

Copyright (c) 2026 Jarno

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
```

## heatshrink

https://github.com/atomicobject/heatshrink (ISC License), by Scott Vokes

The watch compresses workout data with heatshrink. `src/suunto/heatshrink.py`
and `android/core/src/main/kotlin/polkusync/core/Heatshrink.kt` are independent
decoders for that format; no heatshrink source code is included.

## JSch

https://github.com/mwiede/jsch (BSD-style license), version 2.28.10, used
unchanged as a library for the SFTP backup and contained in the APK. It
includes parts of JZlib (same license, Copyright (c) 2000-2011 ymnk,
JCraft,Inc.) and jBCrypt.

```
JSch 0.0.* was released under the GNU LGPL license.  Later, we have switched 
over to a BSD-style license. 

------------------------------------------------------------------------------
Copyright (c) 2002-2015 Atsuhiko Yamanaka, JCraft,Inc. 
All rights reserved.

Redistribution and use in source and binary forms, with or without
modification, are permitted provided that the following conditions are met:

  1. Redistributions of source code must retain the above copyright notice,
     this list of conditions and the following disclaimer.

  2. Redistributions in binary form must reproduce the above copyright 
     notice, this list of conditions and the following disclaimer in 
     the documentation and/or other materials provided with the distribution.

  3. The names of the authors may not be used to endorse or promote products
     derived from this software without specific prior written permission.

THIS SOFTWARE IS PROVIDED ``AS IS'' AND ANY EXPRESSED OR IMPLIED WARRANTIES,
INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND
FITNESS FOR A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL JCRAFT,
INC. OR ANY CONTRIBUTORS TO THIS SOFTWARE BE LIABLE FOR ANY DIRECT, INDIRECT,
INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT
LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA,
OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF
LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE,
EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
```

```
jBCrypt is subject to the following license:

/*
 * Copyright (c) 2006 Damien Miller <djm@mindrot.org>
 *
 * Permission to use, copy, modify, and distribute this software for any
 * purpose with or without fee is hereby granted, provided that the above
 * copyright notice and this permission notice appear in all copies.
 *
 * THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL WARRANTIES
 * WITH REGARD TO THIS SOFTWARE INCLUDING ALL IMPLIED WARRANTIES OF
 * MERCHANTABILITY AND FITNESS. IN NO EVENT SHALL THE AUTHOR BE LIABLE FOR
 * ANY SPECIAL, DIRECT, INDIRECT, OR CONSEQUENTIAL DAMAGES OR ANY DAMAGES
 * WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR PROFITS, WHETHER IN AN
 * ACTION OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS ACTION, ARISING OUT OF
 * OR IN CONNECTION WITH THE USE OR PERFORMANCE OF THIS SOFTWARE.
 */
```

## Gradle Wrapper

`android/gradlew`, `android/gradlew.bat` and
`android/gradle/wrapper/gradle-wrapper.jar` are the unmodified Gradle Wrapper
(Apache License 2.0, https://gradle.org).

## Data used at run time

Map tiles and place names come from OpenStreetMap services and are
© OpenStreetMap contributors (ODbL, https://www.openstreetmap.org/copyright).
The optional topographic layer is © OpenTopoMap (CC-BY-SA). The optional
cycling map is CyclOSM, served by OpenStreetMap France. The optional route
overlays (hiking, cycling, mountain biking) are from Waymarked Trails
(CC BY-SA 3.0 DE, https://waymarkedtrails.org). None of this is part of this
repository; the app shows the attribution on the map.

The GPS assistance data for the watch is a file the app downloads from a
server run by Suunto (devices.suunto-operations.com), the same file the
vendor app fetches, and passes on to the watch unchanged. It is not part of
this repository, and no terms of use for that server are known to this
project.
