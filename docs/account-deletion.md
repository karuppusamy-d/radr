# Account deletion

Riders can delete their account in the app and, without the app, by email. Google Play [requires both ways](https://support.google.com/googleplay/android-developer/answer/13327111): one in the app and one on a web page.

## In the app

**Settings > Account > Delete account** is shown while somebody is signed in. The rider reads what goes and what stays, then enters the password again or confirms with Google. The deletion takes effect at once and cannot be undone.

[`AccountRepository.deleteAccount`](../app/src/main/java/net/techbuz/ridehud/data/account/AccountRepository.kt) does this in order:

1. Sign in again. An unlocked phone is then not enough to delete an account, and Firebase accepts the deletion only soon after a sign-in. With Google, the address must be the one of the account before Firebase is asked, because Firebase would create a new account for an address it does not know.
2. Leave the current group ride, which needs the account. This is not undone when a later step fails.
3. Delete the account. The Play build asks the backend. Builds without a backend, such as FOSS, ask Firebase directly.
4. Forget the sign-in on the phone and the names of [blocked riders](group-rides-connection.md#what-the-phone-does-by-itself). Maps, places, trips and settings stay, because they belong to the phone and not to the account.

When the connection drops or the server fails, the app tries once more. If that fails too, the rider stays signed in and sees the support address.

An account whose email address was never confirmed cannot sign in, so it can only be deleted by email.

## On the backend

[`POST /v1/account/delete`](backend-proxy.md#post-v1accountdelete) deletes the account at Firebase first and then erases the rider's `SubjectQuota` object, with the free maps claimed, the request counts and the [blocks](group-rides-server.md#blocking). Before that it takes its notes out of the objects of the accounts it blocked or was blocked by. In this order a failure never leaves an account that has lost its data. An account that is already gone counts as deleted, so a second try finishes the work.

`SubjectQuota` also erases itself after 365 days without a request. This covers accounts that were deleted in the Firebase console.

| Data | What happens |
|---|---|
| Name, email address and password at Firebase | Deleted at once. Google removes them from its systems and backups [within 180 days](https://firebase.google.com/support/privacy) |
| Claimed maps and request counts | Deleted at once from the app, or at most 365 days after the last request when the account was deleted by hand |
| Blocks, in both directions and with both accounts | The same |
| Cached purchase check | Expires by itself, within an hour at most |
| Group ride | The rider leaves it. The ride deletes itself when it ends |
| Cloudflare's recovery copy of `SubjectQuota` and `RideRoom` | May stay for up to 30 days after the deletion ([point-in-time recovery](https://developers.cloudflare.com/durable-objects/api/sqlite-storage-api/)). It holds no readable name or email address, and the content of a group ride is encrypted |
| Google Play purchases | Kept by Google. A purchase is bound to the deleted account and cannot move to a new one. A subscription has to be canceled in Google Play |

## On the web

[`web/delete-account/index.html`](../web/delete-account/index.html) is served at `https://ridehud.techbuz.net/delete-account` by the [invite page Worker](group-rides-invite-page.md) and deployed with it. Put this address into Play Console under **App content > Data safety**, as the account deletion URL.

Change the page, the table above and the Data safety form together.

## Requests by email

The page promises that the account is gone within 30 days and that the rider gets an answer.

1. Check that the request comes from the address of the account. If it does not, write to the address of the account and wait for a confirmation from there.
2. In the **production** Firebase project, open **Authentication > Users**, search for the address and delete the account.
3. Answer that the account is deleted, and remind the rider to cancel a subscription in Google Play.

## Tests

- `DeleteAccountTest` and `DeleteAccountCardTest` in `:app`
- `account.test.ts`, `invite-page.test.ts` and `worker.integration.test.ts` in `backend/worker`
- `python3 tools/invite-page/check_invite_page.py` for the web page
