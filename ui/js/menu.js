/* Adds a "Role Explorer" link to the IdentityIQ user menu for people with the right. */
(function () {
  function addLink() {
    var ctx = (window.SailPoint && SailPoint.CONTEXT_PATH) || '/identityiq';
    var href = ctx + '/plugins/pluginPage.jsf?pn=RoleExplorer';
    var menu = document.querySelector('ul.navbar-right li.dropdown ul.dropdown-menu') ||
               document.querySelector('#userMenu ul.dropdown-menu');
    if (!menu || menu.querySelector('.rx-menu-link')) return;
    var li = document.createElement('li');
    li.className = 'rx-menu-link';
    li.setAttribute('role', 'presentation');
    var a = document.createElement('a');
    a.href = href;
    a.setAttribute('role', 'menuitem');
    a.textContent = 'Role Explorer';
    li.appendChild(a);
    menu.insertBefore(li, menu.firstChild);
  }
  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', addLink);
  } else {
    addLink();
  }
})();
