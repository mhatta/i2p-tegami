Tegami mail for Windows
=======================

Mail over I2P for a computer without the Java I2P router. Java is inside;
nothing else is needed but an I2P router with I2CP enabled on
127.0.0.1:7654:

- i2pd: in i2pd.conf, in the section [i2cp], "enabled = true"; restart i2pd.
- Java I2P: Configure > Clients > "I2P Client Interface". With this router
  the plugin is the simpler choice.

Starting it
-----------

Unpack the zip where you like and start tegami-mail.exe. A window with
messages opens, and the page in your browser. Windows may warn about an
unknown publisher: the program is not signed.

To open the page again later, start tegami-mail.exe once more. Only the
page opened last works; other users of this computer cannot open one.

Stop it with Quit on the page, or by closing the window with the messages.
Mail is fetched only while Tegami runs and is unlocked; the network keeps
it for 100 days.

Your mail and keys are in %LOCALAPPDATA%\Tegami. Keep a copy: without
them, and without your password, nobody can get your addresses back.

Updating
--------

Quit, then replace this folder by the one of the new version. Tegami does
not look for new versions by itself; see
https://github.com/mhatta/i2p-tegami/releases

Settings, such as other ports, are explained in tegami-mail.conf.example.
