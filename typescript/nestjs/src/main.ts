import 'reflect-metadata';
import { NestFactory } from '@nestjs/core';
import { json, raw } from 'express';
import { AppModule } from './app.module.js';

async function bootstrap(): Promise<void> {
  const app = await NestFactory.create(AppModule, { bodyParser: false });
  // Documents arrive as raw bytes; only the JSON endpoints parse JSON.
  app.use(raw({ type: '*/*', limit: '32mb' }));
  app.use(json({ limit: '32mb' }));
  await app.listen(8080);
}

void bootstrap();
