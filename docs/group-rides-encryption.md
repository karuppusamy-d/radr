# Group rides: keys and encrypted formats

This page gives every byte that phones in a group ride exchange or keep, so that it can be checked, or built again on another platform, without reading Kotlin. It describes pull requests 2 and 6 of [the plan](group-rides-plan.md#encryption-and-keys). [group-rides-positions.md](group-rides-positions.md) says when the app sends a [position record](#position-records). [group-rides-server.md](group-rides-server.md) says how the encrypted fields travel.

The code is in [`data/group/`](../app/src/main/java/net/techbuz/ridehud/data/group/), and all cryptography comes from [Google Tink](https://github.com/tink-crypto/tink-java) (`tink-android`, Apache 2.0). [`group-ride-vectors-v1.json`](../app/src/test/resources/group-ride-vectors-v1.json) holds an example of everything below. It was made by a separate implementation of this page with PyNaCl and pyca/cryptography, not by the app.

## Building blocks

| Name here | Algorithm |
|---|---|
| `HKDF(secret, use)` | HKDF-SHA256 (RFC 5869). Input key: `secret`, 32 bytes. Salt: the ride ID, 16 bytes. Info: the label of `use`. Output: 32 bytes. |
| `AEAD(key, ad, content)` | XChaCha20-Poly1305 with a random 24-byte nonce. Output: nonce (24), ciphertext (as long as the content), tag (16). |
| `HPKE(public key, info, content)` | RFC 9180, base mode, one message: DHKEM(X25519, HKDF-SHA256), HKDF-SHA256, AES-256-GCM. `info` as given, HPKE's own associated data empty. Output: encapsulated key (32), ciphertext, tag (16). |

- Tink runs in raw mode, so no output has its 5-byte prefix.
- Every secret is 32 random bytes from the system's secure random generator. Nonces and HPKE's one-time keys are made by Tink for each message, and the code offers no way to set them.
- Numbers are big-endian and unsigned. Text is UTF-8. In links and JSON, bytes are base64url without padding, and a last character whose unused bits are not zero is refused.
- Anything that does not decrypt, or does not have exactly the form on this page, is a failure without a reason. It never throws.

### Labels

A label is ASCII: `group-ride/v1`, one space, then the name in the tables below. The app's name is not part of any label. A change to any format here needs `v2`, and a new version in the link.

### Associated data

`AEAD` gets this as associated data and `HPKE` gets it as `info`, always built the same way:

| Part | Bytes |
|---|---|
| Label of the purpose | varies |
| Zero byte, which ends the label | 1 |
| Ride ID | 16 |
| Key number | 1 |
| Member number | 1 |

The purpose decides whether the last two are used. If not, they are 0:

| Purpose | Key number | Member number |
|---|---|---|
| `preview`, `join request`, `route` | 0 | 0 |
| `accept box`, `change box` | The key inside the box | The rider who gets the box |
| `roster`, `invite`, `regroup` | The ride key it is encrypted with | 0 |
| `checkin` | The ride key it is encrypted with | The rider it belongs to |

A join request cannot name a member number, because the server gives it out afterwards. The key box and the roster bind it to the rider's public key instead.

## Keys

| Key | Where it comes from | Used for |
|---|---|---|
| Invite secret | Random, a new one for every link | Only as input for the next two |
| Invite key | `HKDF(invite secret, "invite key")` | Preview, join requests, outer layer of an accept box |
| Join token | `HKDF(invite secret, "join token")` | Sent to the server in `X-Ride-Join-Token`. The server keeps the SHA-256 of these 32 bytes. |
| Rider key pair | Random X25519 key, one per phone and ride | Inner layer of key boxes |
| Ride key, number 0 to 255 | Random | Only as input for the next three |
| Box key | `HKDF(ride key, "box key")` | Outer layer of the box with the next ride key |
| Item key | `HKDF(ride key, "item key")` | Roster, invite, regroup stop, check-ins |
| Position key | `HKDF(ride key, "position key")` | Position records |
| Route key | Random, a new one for every uploaded package | The route package |

## Invite link

`https://<host>/j/1<ride ID, 22 characters>#<invite secret, 43 characters>`

The `1` is the format version. A `2` to `9` in its place means a newer format, and the app says that it needs an update. Anything else is not an invite, including another host, a query, or extra characters. The scheme and host may be in capitals.

## Key boxes

Both kinds hold a 32-byte ride key in two layers and are 120 bytes long. A box of any other length is refused before it is decrypted.

| | Accept box | Change box |
|---|---|---|
| Made when | The leader lets a rider in | The leader removes a rider |
| Holds | The current ride key | The next ride key, number + 1 |
| Inner layer, 80 bytes | `HPKE(rider's public key, ad, ride key)` | The same |
| Outer layer | `AEAD(invite key, ad, inner)` | `AEAD(box key of the previous ride key, ad, inner)` |
| Purpose in `ad`, both layers | `accept box` | `change box` |

Rules for opening:

1. A phone without a ride key opens its lowest box as an accept box. The invite opens nothing after that, because many people may have the link.
2. Every further box must be a change box with exactly the next number, up to `key` in the server's ride state. Boxes with other numbers are skipped.
3. Two boxes with the same number count as none, because which one is used would depend on their order.
4. At the first box that is missing or does not open, the phone keeps the keys it has so far and reports the number of the first key it lacks. A newest box that the server left out is reported in the same way. A phone without any key reports its lowest box, or `key` if it got none.
5. The leader's phone makes a new key but starts to use it only when its own box comes back from the server. If it made two after a lost answer, this shows which one counts. Until then the code lets the new key do nothing but encrypt the roster, invite and regroup stop that go with the change.

No change is possible at key 255, or with two riders of the same number.

## Contents

These are the bytes inside `AEAD`. The first byte is the content version, 1. After the last field nothing may follow. A **name** is one byte for its length in UTF-8 bytes, then the text.

| Content | Fields after the version, with sizes in bytes | Encrypted with |
|---|---|---|
| Join request | Public key (32), rider's name | Invite key |
| Preview | Length in metres (4, at most 2,147,483,647), number of regroup stops (1), ride name, leader's name | Invite key |
| Roster | Route key (32), number of riders (1, not 0), then for each rider: member number (1), public key (32), name. Member numbers go up, and none appears twice. | Item key |
| Invite | Invite secret (32) | Item key |
| Regroup stop | Change number (4, from 1 to 2,147,483,647), route revision (2), done up to (4, centimetres along the line), then 0 (1) for no stop set by the leader, or 1 (1), distance along the line in centimetres (4, more than "done up to") and the name of the place | Item key |
| Check-in | Check-in number (4, from 1 to 2,147,483,647), route revision (2), distance of the stop along the line in centimetres (4, not 0), server time in milliseconds (8). Always 19 bytes with the version, so 59 encrypted. | Item key |
| Route package | Up to 524,248 bytes, in [a format of its own](group-rides-route.md#package). It starts with its own version too. | Route key |

Names come from other phones, so both sides check them. A rider's name has 1 to 24 Unicode characters (code points) and a ride's name 1 to 40. A name is refused if it has any of these:

- a control character, a line or paragraph separator, or half of a surrogate pair
- a control for the writing direction: U+061C, U+200E, U+200F, U+202A to U+202E, U+2066 to U+2069
- an invisible character that no name needs: U+00AD, U+034F, U+180E, U+200B, U+2060 to U+2064, U+206A to U+206F, U+FEFF
- a space of any kind, or one of the blank letters below, at the start or end
- nothing visible. Spaces, format characters, combining marks and the blank letters U+115F, U+1160, U+2800, U+3164 and U+FFA0 do not count as visible.

The joiners U+200C and U+200D, variation selectors and emoji tag characters are allowed inside a name, because many scripts and emoji need them. So **two names can still look alike**, also with similar letters of two alphabets. The member number tells riders apart, not the name.

The server's 16,384 bytes hold a roster of at least 125 riders. A ride has 20 at a time, so the leader's phone must leave out riders who are gone before the list gets that long.

The name of a regroup stop has up to 60 characters under the same rules, and it may be empty, because many places on a map have no name. A place is only a distance along the shared line, as in the [route package](group-rides-route.md#package), so no phone can be sent to a place away from it. A distance beyond the end of the line, or a revision that is not the one of the phone's route, counts as nothing. What the fields mean for the ride is in [group-rides-regroup.md](group-rides-regroup.md).

### Numbers of regroup stops and check-ins

The leader's phone gives every change of the regroup stop a number one higher than the highest it has seen, also from the leader before. Every phone keeps the content with the highest number and ignores a lower one, also under a new ride key, after a handover and after a restart. If two leaders used the same number, the one that the server delivers last counts, so that all phones agree. Each rider's phone numbers its own check-ins in the same way.

- **This protects** a phone that has already seen the newer content: the server cannot take it back to an older one.
- **It does not protect** a phone that never got the newer content, such as one that has just joined or was offline. The server can hold a change back, and then that phone shows the older stop. A new leader whose phone missed the last change gives a number that the others already have or have passed, and they may ignore that change until the leader makes another one.
- **It does not protect against riders.** Whoever has the ride key and the server's help can write any number, also the highest one. The highest number can be used again, so that a leader can still change the stop and a rider can still check in afterwards.

A content that does not open, has an unknown version or breaks a rule above changes nothing on a phone that holds a good one.

A phone opens the roster, invite and regroup stop only with its newest key, or the server could bring back the roster from before a removal. Check-ins also open with an older key, because each rider's phone replaces its own one when it is online again. The phone keeps the key number with each check-in and refuses one for the same rider under a lower number, also after a restart.

## Position records

A record says where one rider is. It is always 79 bytes, so its length says nothing. Only rides with [`livePositions`](group-rides-server.md#position-records) have them. The code is in [`PositionRecord.kt`](../app/src/main/java/net/techbuz/ridehud/data/group/PositionRecord.kt).

| Part | Bytes | Content |
|---|---|---|
| Header, which the server reads | 7 | Format version, 1 (1), key number (1), member number (1), time sent in seconds since 1970 by the server's clock (4) |
| `AEAD(position key, ad, body)` | 72 | Nonce (24), encrypted body (32), tag (16) |

`ad` is the label `group-ride/v1 position`, a zero byte, the ride ID (16) and the header (7). The key and member number are inside the header, so they do not follow it again as in [the other purposes](#associated-data).

| Body | Bytes | Content |
|---|---|---|
| Latitude, longitude | 4 + 4 | Signed, in steps of 0.0000001 degree |
| Along | 4 | Metres along the shared line, at most 2,147,483,647. Away from the line it is the last place on it. |
| Off the line | 2 | Metres, 65,535 for that or more |
| Route revision | 2 | |
| Speed | 1 | km/h, 255 for that or more |
| Heading | 1 | Steps of 360/256 degrees, clockwise from north |
| Accuracy | 1 | Metres, 255 for that, more or unknown |
| Flags | 1 | 1 on the route, 2 no GPS, 4 arrived, 8 standing |
| Age of the GPS fix | 2 | Seconds, 65,535 for that or more |
| Reserved | 10 | Written as 0 |

A place outside -90 to 90 and -180 to 180 degrees, or a larger "along", makes the whole record invalid. The reserved bytes and the other flags are ignored when read, so that a later version can use them.

A phone keeps the newest record of each rider, in memory only, and refuses:

- one that is not newer than the one it has from that rider, by the time in the header
- one under an older key than the one it has from that rider. Otherwise a removed rider, who still has the old key, could go on writing for others. Until a rider has sent a record with the new key, the old key still counts for them, because their phone may be offline.
- one from more than 60 seconds in the future, by the server's clock, because it would block that rider's later ones

## What the phone keeps

`GroupRideStore` keeps one ride in the folder `group-ride` of the app's private files:

| File | Content |
|---|---|
| `ride.bin` | JSON with the ride ID, the account it belongs to, the server's time when the phone last heard it, role, own number, private key, invite secret, preview, the join request as it was sent, ride keys, roster, regroup stop, each rider's check-in with its key number, the name and server version of the route file, whether this rider has agreed to live positions, the server's last state, and the commands the server has not answered yet with their exact bytes. Encrypted with AES-256-GCM: IV (12), ciphertext, tag (16), with `group-ride/v1 store` as associated data. |
| `route-<SHA-256 of the file>` | The route package as the server has it, still encrypted with the route key |
| `errands.json` | What the server still has to hear about rides that this phone has already forgotten: "left" or "arrived", each with the ride ID, the account and the number of the place, or the encrypted request to join while there is no number. Not encrypted: without the account's sign-in it is worth nothing, and a broken Keystore must not keep a rider in a ride. |

- The AES key is in the Android Keystore under `ridehud.group.ride.v1` and never leaves it.
- `load()` has four results: no ride, the ride, `Unreadable` and `TryLater`.
  - `Unreadable` means that the ride is lost: the Keystore key is missing or invalidated, the tag is wrong, or the content does not parse, for example because another version wrote it. **Only this is a reason for the app to delete, and only after a second `load()` says the same**, because Android 11 and older may also report a missing key while the Keystore is not answering.
  - `TryLater` is everything else, such as a Keystore that is busy or a file that cannot be read just now. The ride may be fine. If it stays like this, the rider can choose to give the ride up, and the app then calls `delete()`.
- Loading never changes or deletes a file. `save()` replaces the files whatever state they are in, also with another ride. If it fails, the old ride is still there and nothing new is left behind. With a Keystore key that no longer works it fails until `delete()` has removed the key.
- `delete()` removes the ride, its route and the Keystore key. `errands.json` stays until the server has answered, or until the app starts and the ride is too old to exist.
- A route file that is damaged, missing or cannot be read costs only the route. The phone then also forgets the version, so it gets the route again.
- The app uses one instance of the store, because its lock belongs to the instance.
- [`backup_rules.xml`](../app/src/main/res/xml/backup_rules.xml) and [`data_extraction_rules.xml`](../app/src/main/res/xml/data_extraction_rules.xml) keep the folder out of cloud backups and transfers to a new phone.
- The classes that hold secrets, names or the ride ID do not print them, and no exception leaves the store, because errors of the JSON parser quote their input.

## Known limits

These follow from the approved plan and are listed for the outside review.

- **The invite link is a trust anchor.** Someone who has the link and also controls the server can replace a guest's public key or give a guest a false ride key.
- **A removed rider who controls the server** can forge the next change box, because they have the previous ride key. A server that works with them could also just hold back the key change.
- **Old data under the same key (question for the review).** A dishonest server can take a phone back to an older roster or invite under the same ride key, also when the phone has already seen the newer one. This is more than a delay: a new leader can get the secret of a cancelled link, and an old roster brings back its earlier route with it. Regroup stops and check-ins have [a number](#numbers-of-regroup-stops-and-check-ins) that stops this for phones that saw the newer one. Do the roster and the invite need one before the format is final?
- **Riders are not told apart by keys.** Anyone who has the ride key can, with the server's help, write another rider's check-in or position, or a roster. A key change ends this for a removed rider, except for check-ins and positions: until a rider has sent one of that kind with the new key, and a phone has received it, a removed rider and the server together can still write it for that rider with the old one. For positions this window opens again whenever the app starts, because a phone keeps them only in memory.
- **Times are visible.** The server sees who sends a position when, and so who has a signal and who is riding. It cannot see where.
- **Lengths are visible.** The server sees how long each encrypted field is, and so roughly how long a name is and how many riders the roster has. From the length of a regroup stop it can tell whether the leader set or cleared one, and how long the name of the place is. All check-ins have the same length.
- **No forward secrecy inside a ride.** Whoever gets a phone's private key and the server's boxes can open all ride keys that the phone had. Both are deleted when the ride ends.
