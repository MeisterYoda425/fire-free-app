'use strict';
Promise.all([Offline.load(), Films.load()]).then(() => {
  if (S.token) { if (S.eq) addEventListener('pointerdown', () => Music.eq(S.eq), {once: true}); Music.restore(); Films.sync(); }
  route();
  setTimeout(() => Update.check(), 5000);
});
