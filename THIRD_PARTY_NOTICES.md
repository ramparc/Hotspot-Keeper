# Third-party notices

Parts of Hotspot Keeper are based on code from **Nag Killer** by jasoisjaso
(https://github.com/jasoisjaso/byd-nag-killer):

- the background helper: the watchdog script (`hk_watchdog.sh`), the helper's alive ping
  (`HelperPing`), starting it over the car's own debugging connection (`AdbSetup`) and the
  notification-access revive after a full restart (`ReviveListener`);
- the car's own debugging connection (`AdbLocal`).

That code was used from Nag Killer releases published under the MIT licence (every
release up to 24 Dec 2026). Its notice:

```
MIT License

Copyright (c) 2026 jasoisjaso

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
