mod home;

use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jbyteArray, jstring};
use jni::JNIEnv;

fn to_jbyte_array<'local>(env: &mut JNIEnv<'local>, bytes: &[u8]) -> jbyteArray {
    match env.byte_array_from_slice(bytes) {
        Ok(arr) => arr.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_abhishek_ame_music_data_innertube_AndroidNativeParser_parseHomeBytes<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    raw_json: JByteArray<'local>,
) -> jbyteArray {
    let Ok(bytes) = env.convert_byte_array(&raw_json) else {
        return std::ptr::null_mut();
    };
    let Ok(feed) = home::parse_home(&bytes) else {
        return std::ptr::null_mut();
    };
    let wire = home::encode_home_feed(&feed);
    to_jbyte_array(&mut env, &wire)
}

#[no_mangle]
pub extern "system" fn Java_com_abhishek_ame_music_data_innertube_AndroidNativeParser_parseHomeContinuationBytes<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    raw_json: JByteArray<'local>,
) -> jbyteArray {
    let Ok(bytes) = env.convert_byte_array(&raw_json) else {
        return std::ptr::null_mut();
    };
    let Ok(feed) = home::parse_home_continuation(&bytes) else {
        return std::ptr::null_mut();
    };
    let wire = home::encode_home_feed(&feed);
    to_jbyte_array(&mut env, &wire)
}

#[no_mangle]
pub extern "system" fn Java_com_abhishek_ame_music_data_innertube_AndroidNativeParser_collectSongsDeepBytes<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    raw_json: JByteArray<'local>,
    show: JString<'local>,
) -> jbyteArray {
    let Ok(bytes) = env.convert_byte_array(&raw_json) else {
        return std::ptr::null_mut();
    };
    let show_owned: Option<String> = if show.is_null() {
        None
    } else {
        env.get_string(&show).ok().map(Into::into)
    };
    let Ok(songs) = home::collect_songs_deep(&bytes, show_owned.as_deref()) else {
        return std::ptr::null_mut();
    };
    let wire = home::encode_songs(&songs);
    to_jbyte_array(&mut env, &wire)
}

#[no_mangle]
pub extern "system" fn Java_com_abhishek_ame_music_data_innertube_AndroidNativeParser_extractVisitorData<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    raw_json: JByteArray<'local>,
) -> jstring {
    let Ok(bytes) = env.convert_byte_array(&raw_json) else {
        return std::ptr::null_mut();
    };
    let Some(visitor_data) = home::extract_visitor_data(&bytes) else {
        return std::ptr::null_mut();
    };
    match env.new_string(&visitor_data) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}
