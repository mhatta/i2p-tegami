I2P-Tegami node on Windows
==========================

This package carries its own Java runtime; nothing else needs to be
installed except an I2P router (Java I2P or i2pd) with I2CP enabled on
127.0.0.1:7654. In Java I2P: Configure > Clients > "I2P Client
Interface" (I2CP), enabled and running.

Trying it out
-------------

    tegami-node.exe --config conf\tegami.conf

The node prints its destination, keeps its data in conf\data and stops
with Ctrl+C. `tegami-node.exe --version` prints the version.

Before you delete this directory, or start a newer version from another
one, stop the node and copy conf\data to the new version's conf
directory. With an empty one the node makes new keys and becomes another
node: a built-in node's destination is lost then.

Running it in the background
----------------------------

To keep the node running after the terminal is closed (like "&" with
nohup on Linux), start it from PowerShell without a window, in the
directory where this package was unpacked:

    New-Item -ItemType Directory -Force logs | Out-Null
    Start-Process -FilePath .\tegami-node.exe `
        -ArgumentList '--config','conf\tegami.conf' `
        -WorkingDirectory $PWD -WindowStyle Hidden `
        -RedirectStandardOutput logs\out.log -RedirectStandardError logs\err.log

The node runs in a console of its own, so closing the terminal does not
stop it. Its log is in logs\err.log. Stop it with

    Stop-Process -Name tegami-node

This ends the process at once: the node does not save its peers or close
its I2P session as it does on Ctrl+C (it saves its peers every ten
minutes anyway, and node.key is not affected). The node also stops when
you sign out of Windows; to keep it running across sign-outs and
restarts, run it as a service (below).

Running it as a service
-----------------------

Run these in an administrator's PowerShell, from the directory where
this package was unpacked (for example C:\Program Files\tegami-node).

1. The configuration and the data go to %ProgramData%\tegami-node,
   writable by the service account (LocalService) and nobody else:

       $d = "$env:ProgramData\tegami-node"
       New-Item -ItemType Directory -Force $d | Out-Null
       $list = "$PWD\conf\builtin-nodes.txt".Replace('\', '/')
       $conf = (Get-Content conf\tegami.conf -Raw) `
           -replace '(?m)^builtin\.nodes[^\r\n]*', "builtin.nodes = $list"
       [IO.File]::WriteAllText("$d\tegami.conf", $conf)
       icacls $d /inheritance:r /grant:r "SYSTEM:(OI)(CI)F" "Administrators:(OI)(CI)F" "NT AUTHORITY\LocalService:(OI)(CI)M"

   The built-in nodes list stays in this package, and tegami.conf there
   points to it, so an update brings the current list. If you move this
   directory, change builtin.nodes. Edit the rest there if needed
   (send.rate).

2. Download WinSW 2.12 (WinSW-x64.exe) from
   https://github.com/winsw/winsw/releases, save it in the "windows"
   directory of this package as tegami-node-service.exe, next to
   tegami-node-service.xml.

3. Install and start the service:

       windows\tegami-node-service.exe install
       windows\tegami-node-service.exe start
       windows\tegami-node-service.exe status

   The log is in %ProgramData%\tegami-node\logs, the node's destination
   in %ProgramData%\tegami-node\data\destination.txt, its line for a
   list of built-in nodes in builtin-line.txt beside it, and the status on
   http://127.0.0.1:7673/status.

To update: stop the service, replace this package's files (keep the
"windows" directory's tegami-node-service.exe), start the service. The
data in %ProgramData%\tegami-node stays.

Versions up to 0.4.0 came without the built-in nodes list. If you set the
service up with one of them, change this line once in
%ProgramData%\tegami-node\tegami.conf, with the directory of this package
and "/" instead of "\":

    builtin.nodes = C:/Program Files/tegami-node/conf/builtin-nodes.txt

and delete the old %ProgramData%\tegami-node\builtin-nodes.txt, if any.

To remove: windows\tegami-node-service.exe stop, then uninstall. Delete
%ProgramData%\tegami-node only if the node's keys (data\node.key and
data\relay.keys) are no longer needed: a built-in node's destination is
lost with them.

The key files are protected by the directory's permissions above; Windows
has no file modes like the 0600 used on Linux.
