//! gRPC так, как его делает Xray: один долгий запрос HTTP/2, данные в обе стороны идут сообщениями.
//!
//! Сообщение это заголовок gRPC (признак сжатия и длина) и protobuf с полем `bytes data = 1`. В режиме
//! multi поле может повторяться, поэтому при чтении куски складываются подряд.

use crate::{
    config::Config,
    protocol::{BoxIo, Target, VlessIo},
};
use bytes::{Buf, BufMut, Bytes, BytesMut};
use h2::{RecvStream, SendStream, client};
use http::{Method, Request, StatusCode, Version, header};
use percent_encoding::{AsciiSet, NON_ALPHANUMERIC, utf8_percent_encode};
use std::{
    future::Future,
    io,
    pin::Pin,
    task::{Context, Poll, ready},
};
use tokio::{
    io::{AsyncRead, AsyncWrite, AsyncWriteExt, ReadBuf},
    task::JoinHandle,
};

const MAX_WRITE: usize = 16 * 1024;
/// Сообщения больше этого не принимает и сам gRPC.
const MAX_MESSAGE: usize = 4 * 1024 * 1024;
const WINDOW: u32 = 1024 * 1024;
const DATA_FIELD: u8 = 0x0a;

/// То же, что `url.PathEscape` в Go: сервер сравнивает путь буквально.
const PATH: &AsciiSet = &NON_ALPHANUMERIC
    .remove(b'-')
    .remove(b'_')
    .remove(b'.')
    .remove(b'~')
    .remove(b'$')
    .remove(b'&')
    .remove(b'+')
    .remove(b'=')
    .remove(b':')
    .remove(b'@');

pub(crate) struct Grpc {
    uri: http::Uri,
}

impl Grpc {
    pub fn new(service: &str, mode: &str, authority: &str) -> Result<Self, String> {
        let stream = match mode {
            "" | "gun" => "Tun",
            "multi" => "TunMulti",
            _ => return Err("Неверный режим gRPC".into()),
        };
        if service.starts_with('/') {
            return Err("Свой путь gRPC не поддерживается".into());
        }
        let service = utf8_percent_encode(service, PATH);
        let uri = format!("https://{authority}/{service}/{stream}")
            .parse()
            .map_err(|_| "Неверный адрес gRPC")?;
        Ok(Self { uri })
    }
}

fn failed(reason: &str) -> io::Error {
    io::Error::other(format!("[grpc] {reason}"))
}

fn stopped() -> io::Error {
    io::Error::new(io::ErrorKind::BrokenPipe, "[grpc] upload stopped")
}

struct Driver(JoinHandle<()>);
impl Drop for Driver {
    fn drop(&mut self) {
        self.0.abort();
    }
}

pub(crate) async fn connect(config: &Config, target: &Target, io: BoxIo) -> io::Result<BoxIo> {
    let grpc = config.grpc.as_ref().ok_or_else(|| failed("unsupported transport configuration"))?;
    let (client, connection) = client::Builder::new()
        .initial_window_size(WINDOW)
        .initial_connection_window_size(WINDOW)
        .handshake::<_, Bytes>(io)
        .await
        .map_err(|_| failed("HTTP/2 handshake failed"))?;
    let driver = Driver(tokio::spawn(async move {
        let _ = connection.await;
    }));
    let request = Request::builder()
        .version(Version::HTTP_2)
        .method(Method::POST)
        .uri(grpc.uri.clone())
        .header(header::CONTENT_TYPE, "application/grpc")
        .header(header::TE, "trailers")
        .header(header::USER_AGENT, "grpc-go/1.77.0")
        .body(())
        .map_err(|_| failed("invalid request"))?;
    let mut client = client.ready().await.map_err(|_| failed("HTTP/2 connection closed"))?;
    let (response, writer) = client.send_request(request, false).map_err(|_| failed("request failed"))?;
    let mut tunnel = GrpcIo {
        response: Some(response),
        body: None,
        input: BytesMut::new(),
        ready: Bytes::new(),
        writer,
        output: Bytes::new(),
        shutdown: false,
        _client: client,
        _driver: driver,
    };
    // Ответ здесь не ждём: сервер начинает отвечать только вместе с первыми данными.
    tunnel.write_all(&target.vless_header(&config.uuid)?).await?;
    tunnel.flush().await?;
    Ok(Box::new(VlessIo::new(Box::new(tunnel))))
}

struct GrpcIo {
    response: Option<client::ResponseFuture>,
    body: Option<RecvStream>,
    input: BytesMut,
    ready: Bytes,
    writer: SendStream<Bytes>,
    output: Bytes,
    shutdown: bool,
    _client: client::SendRequest<Bytes>,
    _driver: Driver,
}

impl GrpcIo {
    fn drain(&mut self, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        while !self.output.is_empty() {
            self.writer.reserve_capacity(self.output.len());
            let mut capacity = self.writer.capacity();
            if capacity == 0 {
                capacity = match ready!(self.writer.poll_capacity(cx)) {
                    Some(Ok(capacity)) => capacity,
                    _ => return Poll::Ready(Err(stopped())),
                };
            }
            if capacity == 0 {
                cx.waker().wake_by_ref();
                return Poll::Pending;
            }
            let part = self.output.split_to(capacity.min(self.output.len()));
            self.writer.send_data(part, false).map_err(|_| stopped())?;
        }
        Poll::Ready(Ok(()))
    }
}

impl AsyncRead for GrpcIo {
    fn poll_read(self: Pin<&mut Self>, cx: &mut Context<'_>, output: &mut ReadBuf<'_>) -> Poll<io::Result<()>> {
        let me = self.get_mut();
        if output.remaining() == 0 {
            return Poll::Ready(Ok(()));
        }
        loop {
            if !me.ready.is_empty() {
                let size = output.remaining().min(me.ready.len());
                output.put_slice(&me.ready.split_to(size));
                return Poll::Ready(Ok(()));
            }
            if let Some(message) = message(&mut me.input)? {
                me.ready = payload(message)?;
                continue;
            }
            if let Some(response) = me.response.as_mut() {
                let response = ready!(Pin::new(response).poll(cx)).map_err(|_| failed("response failed"))?;
                me.response = None;
                if response.status() != StatusCode::OK {
                    return Poll::Ready(Err(failed(&format!("server returned HTTP {}", response.status().as_u16()))));
                }
                me.body = Some(response.into_body());
            }
            let Some(body) = me.body.as_mut() else {
                return Poll::Ready(Err(failed("no response")));
            };
            match ready!(body.poll_data(cx)) {
                Some(Ok(data)) => {
                    body.flow_control().release_capacity(data.len()).map_err(|_| failed("flow control failed"))?;
                    me.input.extend_from_slice(&data);
                }
                Some(Err(_)) => return Poll::Ready(Err(failed("download failed"))),
                None if me.input.is_empty() => return Poll::Ready(Ok(())),
                None => return Poll::Ready(Err(io::ErrorKind::UnexpectedEof.into())),
            }
        }
    }
}

impl AsyncWrite for GrpcIo {
    fn poll_write(self: Pin<&mut Self>, cx: &mut Context<'_>, data: &[u8]) -> Poll<io::Result<usize>> {
        let me = self.get_mut();
        if me.shutdown {
            return Poll::Ready(Err(stopped()));
        }
        if data.is_empty() {
            return Poll::Ready(Ok(0));
        }
        ready!(me.drain(cx))?;
        let size = data.len().min(MAX_WRITE);
        me.output = frame(&data[..size]);
        // Данные уже приняты: что не ушло сразу, уйдёт со следующей записью или с flush.
        match me.drain(cx) {
            Poll::Ready(Err(error)) => Poll::Ready(Err(error)),
            _ => Poll::Ready(Ok(size)),
        }
    }

    fn poll_flush(self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        self.get_mut().drain(cx)
    }

    fn poll_shutdown(self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        let me = self.get_mut();
        if !me.shutdown {
            ready!(me.drain(cx))?;
            me.writer.send_data(Bytes::new(), true).map_err(|_| stopped())?;
            me.shutdown = true;
        }
        Poll::Ready(Ok(()))
    }
}

fn frame(data: &[u8]) -> Bytes {
    let mut field = vec![DATA_FIELD];
    let mut rest = data.len();
    while rest > 127 {
        field.push(rest as u8 | 128);
        rest >>= 7;
    }
    field.push(rest as u8);
    let mut out = BytesMut::with_capacity(5 + field.len() + data.len());
    out.put_u8(0);
    out.put_u32((field.len() + data.len()) as u32);
    out.put_slice(&field);
    out.put_slice(data);
    out.freeze()
}

/// Следующее сообщение целиком, если оно уже пришло.
fn message(input: &mut BytesMut) -> io::Result<Option<Bytes>> {
    if input.len() < 5 {
        return Ok(None);
    }
    let length = u32::from_be_bytes([input[1], input[2], input[3], input[4]]) as usize;
    if input[0] != 0 || length > MAX_MESSAGE {
        return Err(failed("unexpected message"));
    }
    if input.len() < 5 + length {
        return Ok(None);
    }
    input.advance(5);
    Ok(Some(input.split_to(length).freeze()))
}

fn payload(mut message: Bytes) -> io::Result<Bytes> {
    let mut out = BytesMut::with_capacity(message.len());
    while message.has_remaining() {
        if message.get_u8() != DATA_FIELD {
            return Err(failed("unexpected field"));
        }
        let length = varint(&mut message)?;
        if length > message.len() {
            return Err(failed("truncated field"));
        }
        out.extend_from_slice(&message.split_to(length));
    }
    Ok(out.freeze())
}

fn varint(message: &mut Bytes) -> io::Result<usize> {
    let mut value = 0;
    for shift in [0, 7, 14, 21] {
        if !message.has_remaining() {
            break;
        }
        let byte = message.get_u8();
        value |= ((byte & 127) as usize) << shift;
        if byte < 128 {
            return Ok(value);
        }
    }
    Err(failed("invalid length"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_frame_is_read_back_at_every_length_boundary() {
        for size in [1, 127, 128, 16_383, 16_384] {
            let data: Vec<u8> = (0..size).map(|i| (i % 251) as u8).collect();
            let mut input = BytesMut::from(&frame(&data)[..]);
            let message = message(&mut input).unwrap().unwrap();
            assert!(input.is_empty());
            assert_eq!(payload(message).unwrap(), data);
        }
    }

    #[test]
    fn a_message_waits_for_its_last_byte_and_repeated_fields_join() {
        let bytes = [0, 0, 0, 0, 7, DATA_FIELD, 2, b'a', b'b', DATA_FIELD, 1, b'c'];
        let mut input = BytesMut::from(&bytes[..11]);
        assert!(message(&mut input).unwrap().is_none());
        input.put_u8(bytes[11]);
        assert_eq!(payload(message(&mut input).unwrap().unwrap()).unwrap(), "abc");
    }

    #[test]
    fn broken_messages_are_errors() {
        assert!(message(&mut BytesMut::from(&[1, 0, 0, 0, 0][..])).is_err());
        assert!(message(&mut BytesMut::from(&[0, 255, 0, 0, 0][..])).is_err());
        for bad in [&[0x12, 1, 0][..], &[DATA_FIELD][..], &[DATA_FIELD, 5, 1][..], &[DATA_FIELD, 255, 255, 255, 255, 1][..]] {
            assert!(payload(Bytes::copy_from_slice(bad)).is_err());
        }
    }

    #[test]
    fn the_path_is_escaped_like_go_does_it() {
        assert_eq!(Grpc::new("a b/c", "", "example.org").unwrap().uri.path(), "/a%20b%2Fc/Tun");
        assert_eq!(Grpc::new("edge", "multi", "example.org").unwrap().uri.path(), "/edge/TunMulti");
        assert!(Grpc::new("edge", "auto", "example.org").is_err());
        assert!(Grpc::new("/own/path", "", "example.org").is_err());
    }
}
