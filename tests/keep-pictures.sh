#!/bin/bash
# Puts the pictures in folder $1 on a branch of their own ($2), with TOKEN
cd "$1" && rm -rf .git && git init -q -b "$2" && git add . &&
git -c user.name=openfy-ci -c user.email=ci@users.noreply.github.com commit -qm "Screens of $GITHUB_SHA" &&
git push -qf "https://x-access-token:$TOKEN@github.com/$GITHUB_REPOSITORY.git" "$2"
