# Why no mockito-extensions/ here?

Mockito 5.0+ bundles the inline mock-maker into mockito-core and uses it
by default — no need for a `mockito-extensions/org.mockito.plugins.MockMaker`
resource file (the older `mock-maker-inline` shim is obsolete).

If you ever downgrade to mockito-inline < 5.0, recreate the file with the
contents `mock-maker-inline`.
