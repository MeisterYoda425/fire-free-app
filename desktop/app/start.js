'use strict';
Promise.all([Offline.load(), Films.load()]).then(() => {
  Tray.send();
  if (S.token) { if (S.eq) addEventListener('pointerdown', () => Music.eq(S.eq), {once: true}); Music.restore(); Films.sync(); }
  swipe(document.getElementById('mini'), {left: () => Music.next(), right: () => Music.back(), up: () => Music.open(true)});
  swipe(document.getElementById('now'), {left: () => Music.next(), right: () => Music.back(), down: () => Music.open(false)});
  route();
  setTimeout(() => Update.check(), 5000);
});
