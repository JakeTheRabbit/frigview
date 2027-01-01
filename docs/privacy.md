# FrigView privacy policy

This policy covers FrigView 2.4.0 and newer. Earlier versions handle some things differently.

Last changed 30 December 2026.

FrigView talks only to the servers you add. There is no FrigView account, no FrigView server, no advertising and no analytics. The developer never receives your footage, your logins or anything else from the app.

## What stays on your phone

Your server addresses and logins, client certificates, known plates, people and photos, chosen cameras, alert settings, and the newest 80 alerts with their pictures. A picture is deleted along with its alert. FrigView also keeps up to 64 MB of pictures it recently loaded from your servers, so they open faster. The settings, including every login, are encrypted with a key held by Android on this phone. Photos, alert pictures and certificate files sit in the app's private storage, which other apps can't read. FrigView tells Android to leave all of it out of backups, and out of the copy made when you move to a new phone.

## What is sent, and where

Your Frigate server gets your login and your requests for live video, recordings, pictures and events. It also gets the changes you make: moving a camera, switching detection, recording or snapshots on or off, and keeping or deleting an event. When you name a person or vehicle from an event or alert, FrigView writes that name on the event in Frigate, where other people who use your server can see it.

If you add Home Assistant, it gets its access token, any lock, garage door, light or siren command you give, and any phrase you pick for a camera to say. When you talk through a camera, your voice goes to that camera, either directly or through your Frigate server.

Logins go over an encrypted connection. The exception is a server on your home network without one, or one where you turned on "Allow unencrypted logins" yourself.

On a connection without https://, everything else you see and send there isn't encrypted either, such as video, names and commands.

Talking uses the camera's own protocol or RTSP. Neither encrypts your voice. If you fill in "Address for talking (RTSP)", live video and sound come through that address too, also without encryption, except while FrigView uses the outside address of your Frigate server.

If the RTSP address has a password in it, that password can be sent without encryption as well. FrigView refuses to talk through such an address outside your home network, but it doesn't check this for live video. So use a password there only for an address at home or behind your own VPN.

When you talk through a Reolink camera, its login is scrambled, but the connection isn't encrypted. It goes to the address your Frigate server has for that camera.

If your server sits behind another company's service, such as Cloudflare or Nabu Casa, that company's own privacy policy covers what passes through it.

## Microphone

Used only while you talk through a camera. It stops when you tap Stop, leave the camera, lock the phone, or switch to another app or floating video. Nothing you say is recorded by FrigView.

## Notifications and background checks

If you turn alerts on, FrigView keeps a connection to your servers in the background and shows a permanent notification while it does. With app lock on, alerts and the widget leave out pictures and details.

## Sharing

Clips, photos and settings leave the app only when you tap Save, Share or Copy. Shared settings leave out logins, plates and people unless you choose to include them. Copies made for sharing are deleted once they are an hour old and you come back to the app.

A backup holds your servers, every login, alert settings, and known plates and people. It is encrypted with a password you choose, and saved where you choose. If you pick a cloud folder, that company stores the encrypted file. FrigView can't open a backup without the password. Photos, client certificates and accepted certificates aren't in it.

## Deleting your data

Removing a server deletes its logins, certificate, alerts and stored pictures. Removing a plate or person deletes its photo from the phone. A name already written on an event stays in Frigate until the event is deleted or renamed there. Uninstalling FrigView deletes everything it kept on the phone. Recordings on your own servers, and clips you saved to your gallery, stay until you delete them there.

## People on your cameras

You decide what your cameras record and who you name in the app. Check the rules on filming and recording sound where you live.

## Questions

Ask at https://github.com/JakeTheRabbit/frigview/issues. Issues are public, so leave out anything private.
