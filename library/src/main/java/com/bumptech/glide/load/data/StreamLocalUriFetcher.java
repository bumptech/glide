package com.bumptech.glide.load.data;

import android.content.ContentResolver;
import android.content.UriMatcher;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.os.Build.VERSION_CODES;
import android.provider.ContactsContract;
import androidx.annotation.NonNull;
import androidx.annotation.RequiresExtension;
import com.bumptech.glide.load.data.mediastore.MediaStoreUtil;
import java.io.FileNotFoundException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

/** Fetches an {@link java.io.InputStream} for a local {@link android.net.Uri}. */
public class StreamLocalUriFetcher extends LocalUriFetcher<InputStream> {
  /** A lookup uri (e.g. content://com.android.contacts/contacts/lookup/3570i61d948d30808e537) */
  private static final int ID_CONTACTS_LOOKUP = 1;

  /** A contact thumbnail uri (e.g. content://com.android.contacts/contacts/38/photo) */
  private static final int ID_CONTACTS_THUMBNAIL = 2;

  /** A contact uri (e.g. content://com.android.contacts/contacts/38) */
  private static final int ID_CONTACTS_CONTACT = 3;

  /**
   * A contact display photo (high resolution) uri (e.g.
   * content://com.android.contacts/5/display_photo)
   */
  private static final int ID_CONTACTS_PHOTO = 4;

  /**
   * Uri for optimized search of phones by number (e.g.
   * content://com.android.contacts/phone_lookup/232323232
   */
  private static final int ID_LOOKUP_BY_PHONE = 5;

  /** Match the incoming Uri for special cases which we can handle nicely. */
  private static final UriMatcher URI_MATCHER;

  static {
    URI_MATCHER = new UriMatcher(UriMatcher.NO_MATCH);
    URI_MATCHER.addURI(ContactsContract.AUTHORITY, "contacts/lookup/*/#", ID_CONTACTS_LOOKUP);
    URI_MATCHER.addURI(ContactsContract.AUTHORITY, "contacts/lookup/*", ID_CONTACTS_LOOKUP);
    URI_MATCHER.addURI(ContactsContract.AUTHORITY, "contacts/#/photo", ID_CONTACTS_THUMBNAIL);
    URI_MATCHER.addURI(ContactsContract.AUTHORITY, "contacts/#", ID_CONTACTS_CONTACT);
    URI_MATCHER.addURI(ContactsContract.AUTHORITY, "contacts/#/display_photo", ID_CONTACTS_PHOTO);
    URI_MATCHER.addURI(ContactsContract.AUTHORITY, "phone_lookup/*", ID_LOOKUP_BY_PHONE);
  }

  private final boolean enableCancellation;
  private volatile boolean isCancelled;
  private volatile CancellableInputStream cancellableStream;

  public StreamLocalUriFetcher(ContentResolver resolver, Uri uri) {
    this(resolver, uri, /* useMediaStoreApisIfAvailable= */ false, /* enableCancellation= */ false);
  }

  /**
   * useMediaStoreApisIfAvailable is part of an experiment and the constructor can be removed in a
   * future version.
   */
  public StreamLocalUriFetcher(
      ContentResolver resolver, Uri uri, boolean useMediaStoreApisIfAvailable) {
    this(resolver, uri, useMediaStoreApisIfAvailable, /* enableCancellation= */ false);
  }

  /**
   * useMediaStoreApisIfAvailable and enableCancellation are part of experiments and the constructor
   * can be removed in a future version.
   */
  public StreamLocalUriFetcher(
      ContentResolver resolver,
      Uri uri,
      boolean useMediaStoreApisIfAvailable,
      boolean enableCancellation) {
    super(resolver, uri, useMediaStoreApisIfAvailable);
    this.enableCancellation = enableCancellation;
  }

  @Override
  protected InputStream loadResource(Uri uri, ContentResolver contentResolver)
      throws FileNotFoundException {
    InputStream inputStream = loadResourceFromUri(uri, contentResolver);
    if (inputStream == null) {
      throw new FileNotFoundException("InputStream is null for " + uri);
    }
    if (!enableCancellation) {
      return inputStream;
    }
    CancellableInputStream wrapped = new CancellableInputStream(inputStream);
    if (isCancelled) {
      wrapped.cancel();
    }
    cancellableStream = wrapped;
    return wrapped;
  }

  @Override
  public void cancel() {
    if (!enableCancellation) {
      return;
    }
    isCancelled = true;
    CancellableInputStream local = cancellableStream;
    if (local != null) {
      local.cancel();
    }
  }

  /** Exception thrown when reading from a cancelled {@link StreamLocalUriFetcher}. */
  public static final class CancelledIoException extends IOException {
    public CancelledIoException() {
      super("Stream load cancelled");
    }
  }

  /** {@link FilterInputStream} that aborts reads promptly once {@link #cancel()} is called. */
  public static final class CancellableInputStream extends FilterInputStream {
    private volatile boolean cancelled;

    CancellableInputStream(InputStream in) {
      super(in);
    }

    void cancel() {
      cancelled = true;
    }

    public boolean isCancelled() {
      return cancelled;
    }

    public InputStream getWrappedStream() {
      return in;
    }

    @Override
    public int read() throws IOException {
      if (cancelled) {
        throw new CancelledIoException();
      }
      return super.read();
    }

    @Override
    public int read(@NonNull byte[] b, int off, int len) throws IOException {
      if (cancelled) {
        throw new CancelledIoException();
      }
      return super.read(b, off, len);
    }
  }

  private InputStream loadResourceFromUri(Uri uri, ContentResolver contentResolver)
      throws FileNotFoundException {
    switch (URI_MATCHER.match(uri)) {
      case ID_CONTACTS_CONTACT:
        return openContactPhotoInputStream(contentResolver, uri);
      case ID_CONTACTS_LOOKUP:
      case ID_LOOKUP_BY_PHONE:
        // If it was a Lookup uri then resolve it first, then continue loading the contact uri.
        uri = ContactsContract.Contacts.lookupContact(contentResolver, uri);
        if (uri == null) {
          throw new FileNotFoundException("Contact cannot be found");
        }
        return openContactPhotoInputStream(contentResolver, uri);
      case ID_CONTACTS_THUMBNAIL:
      case ID_CONTACTS_PHOTO:
      case UriMatcher.NO_MATCH:
      default:
        if (useMediaStoreApisIfAvailable
            && MediaStoreUtil.isMediaStoreUri(uri)
            && MediaStoreUtil.isMediaStoreOpenFileApisAvailable()) {
          return openMediaStoreFileInputStream(uri, contentResolver);
        } else {
          return contentResolver.openInputStream(uri);
        }
    }
  }

  private InputStream openContactPhotoInputStream(ContentResolver contentResolver, Uri contactUri) {
    return ContactsContract.Contacts.openContactPhotoInputStream(
        contentResolver, contactUri, true /*preferHighres*/);
  }

  @RequiresExtension(
      extension = VERSION_CODES.R,
      version = MediaStoreUtil.MIN_EXTENSION_VERSION_FOR_OPEN_FILE_APIS)
  private InputStream openMediaStoreFileInputStream(Uri uri, ContentResolver contentResolver)
      throws FileNotFoundException {
    AssetFileDescriptor assetFileDescriptor =
        MediaStoreUtil.openAssetFileDescriptor(uri, contentResolver);
    if (assetFileDescriptor == null) {
      throw new FileNotFoundException("FileDescriptor is null for: " + uri);
    }
    try {
      return assetFileDescriptor.createInputStream();
    } catch (IOException exception) {
      try {
        assetFileDescriptor.close();
      } catch (Exception innerException) {
        // Ignored
      }
      throw (FileNotFoundException)
          new FileNotFoundException("Unable to create stream").initCause(exception);
    }
  }

  @Override
  protected void close(InputStream data) throws IOException {
    data.close();
  }

  @NonNull
  @Override
  public Class<InputStream> getDataClass() {
    return InputStream.class;
  }
}
