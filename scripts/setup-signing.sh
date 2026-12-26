#!/usr/bin/env bash
# Run once. Creates the key that signs OpenListen releases, outside this repository, and
# stores it in the repository's GitHub Actions secrets. Safe to run again: it never
# replaces an existing key, it only sends the same one to GitHub again.
set -euo pipefail
umask 077
cd "$(dirname "$0")/.."

dir="${OPENLISTEN_SIGNING_DIR:-$HOME/.openlisten-signing}"
keystore="$dir/openlisten.jks"
password_file="$dir/password.txt"
key_alias=openlisten

repo=
if command -v gh >/dev/null && gh auth status >/dev/null 2>&1; then
    repo=$(gh repo view --json nameWithOwner --jq .nameWithOwner 2>/dev/null || true)
fi

if [ -e "$keystore" ]; then
    if [ ! -s "$password_file" ]; then
        echo "Found $keystore but not its password in $password_file. Restore that file first." >&2
        exit 1
    fi
    echo "Using the existing key in $dir"
else
    if ! command -v keytool >/dev/null; then
        echo "keytool is missing. It comes with any Java JDK." >&2
        exit 1
    fi
    if [ -n "$repo" ]; then
        if ! existing=$(gh secret list --repo "$repo"); then
            echo "Couldn't read the secret names in $repo, so nothing was created." >&2
            exit 1
        fi
        if grep -q '^SIGNING_KEYSTORE_BASE64' <<<"$existing"; then
            echo "$repo already has a signing key, but it isn't in $dir." >&2
            echo "Restore your backup of that folder. A new key couldn't update installed apps." >&2
            exit 1
        fi
    fi
    mkdir -p "$dir"
    chmod 700 "$dir"
    # A password without a keystore is left from an interrupted run, so it can be used.
    if [ ! -s "$password_file" ]; then
        head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n' > "$password_file"
    fi
    rm -f "$keystore.new"
    keytool -genkeypair -keystore "$keystore.new" -storetype PKCS12 -alias "$key_alias" \
        -keyalg RSA -keysize 4096 -validity 36500 -dname "CN=OpenListen" \
        -storepass:file "$password_file"
    mv "$keystore.new" "$keystore"
    echo "Created a signing key in $dir"
fi

if [ -n "$repo" ]; then
    echo "Adding the signing secrets to $repo"
    base64 < "$keystore" | tr -d '\n' | gh secret set SIGNING_KEYSTORE_BASE64 --repo "$repo"
    gh secret set SIGNING_STORE_PASSWORD --repo "$repo" < "$password_file"
    printf '%s' "$key_alias" | gh secret set SIGNING_KEY_ALIAS --repo "$repo"
    gh secret set SIGNING_KEY_PASSWORD --repo "$repo" < "$password_file"
else
    cat <<TEXT

The GitHub command line tool isn't ready for this repository. Either run "gh auth login"
and then this script again, or add four repository secrets by hand on GitHub, under
Settings > Secrets and variables > Actions:

  SIGNING_KEYSTORE_BASE64  what this prints:  base64 < "$keystore" | tr -d '\n'
  SIGNING_STORE_PASSWORD   the contents of    $password_file
  SIGNING_KEY_ALIAS        $key_alias
  SIGNING_KEY_PASSWORD     the contents of    $password_file
TEXT
fi

cat <<TEXT

IMPORTANT: back up $dir somewhere private, such as a password manager or USB drive.
GitHub never shows secrets again. Without this folder, you can't move to another
repository or replace a lost secret, and installed copies couldn't be updated any more.
Never add it to the repository.
TEXT
